package app.mizan;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Test helpers for {@link ConcurrencyIT}: run callables on virtual threads that all wait on one start latch, and a
 * reflective bridge to package-private fixtures of other test packages (the concurrency lane owns only this folder, so
 * it reuses the module lanes' fixtures instead of copying their SQL).
 */
final class Races {

    static final Duration TIMEOUT = Duration.ofMinutes(3);

    private Races() {
    }

    /**
     * Starts every call on its own virtual thread, releases them together with one latch and returns their results in
     * submission order. A call that throws yields its exception as the result (the caller decides what a loser is).
     */
    static List<Object> race(List<? extends Callable<?>> calls) throws InterruptedException {
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Callable<?> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        return call.call();
                    } catch (Exception | AssertionError e) {
                        return e;
                    }
                }));
            }
            if (!ready.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new IllegalStateException("the racers never got ready");
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : futures) {
                try {
                    results.add(f.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    results.add(e.getCause());
                } catch (TimeoutException e) {
                    throw new IllegalStateException("a racer did not finish within " + TIMEOUT, e);
                }
            }
            return results;
        }
    }

    /** {@code n} copies of one call. */
    static List<Callable<Object>> times(int n, Callable<Object> call) {
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            calls.add(call);
        }
        return calls;
    }

    /** Calls a static method of a (possibly package-private) test class by name and arity. */
    static Object callStatic(String className, String method, Object... args) {
        try {
            Class<?> type = Class.forName(className);
            for (Method m : type.getDeclaredMethods()) {
                if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m.invoke(null, args);
                }
            }
            throw new IllegalArgumentException(className + "." + method + "/" + args.length + " not found");
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}

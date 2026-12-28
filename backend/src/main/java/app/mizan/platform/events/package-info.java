/**
 * Live updates: {@link app.mizan.platform.events.EventHub} publishes tenant-scoped events after commit and streams them
 * to browsers over Server-Sent Events, starting with a snapshot from each
 * {@link app.mizan.platform.events.TopicSnapshotProvider}.
 *
 * <p>Exposed to the other application modules as the named interface {@code platform-events}.
 */
@NamedInterface("platform-events")
package app.mizan.platform.events;

import org.springframework.modulith.NamedInterface;

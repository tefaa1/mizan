package app.mizan.intake.internal.pipeline;

import app.mizan.intake.IntakeApi;
import app.mizan.intake.IntakeSeedApi;
import app.mizan.intake.internal.template.TemplateDslCodec;
import app.mizan.intake.internal.template.TemplateManifest;
import app.mizan.platform.party.Parties;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link IntakeSeedApi}: installs the shipped manifests with {@code seedInstalls = true} (docs/spec/intake.md 6.10). */
@Service
public class IntakeSeed implements IntakeSeedApi {

    private final IntakeApi intake;
    private final Parties parties;

    public IntakeSeed(IntakeApi intake, Parties parties) {
        this.intake = intake;
        this.parties = parties;
    }

    /** The shipped manifests, in {@link TemplateManifest#R1_RESOURCES} order. */
    public static List<TemplateManifest> manifests() {
        return read(TemplateManifest.R1_RESOURCES);
    }

    /** The built-in R2 manifests ({@link TemplateManifest#BUILTIN_RESOURCES}). */
    public static List<TemplateManifest> builtIns() {
        return read(TemplateManifest.BUILTIN_RESOURCES);
    }

    private static List<TemplateManifest> read(List<String> resources) {
        List<TemplateManifest> manifests = new ArrayList<>();
        for (String resource : resources) {
            try (InputStream in = IntakeSeed.class.getClassLoader().getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IllegalStateException("Missing template resource " + resource);
                }
                manifests.add(TemplateDslCodec.readManifest(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return manifests;
    }

    @Override
    public List<String> seedSampleFiles() {
        return manifests().stream().filter(TemplateManifest::seedInstalls).map(TemplateManifest::sampleFile).toList();
    }

    @Override
    @Transactional
    public List<IntakeApi.InstalledTemplate> installSeedTemplates(Function<String, byte[]> samples) {
        List<IntakeApi.InstalledTemplate> installed = new ArrayList<>();
        for (TemplateManifest manifest : manifests()) {
            if (!manifest.seedInstalls()) {
                continue;
            }
            byte[] sample = samples.apply(manifest.sampleFile());
            if (sample == null) {
                throw new IllegalArgumentException("Missing sample " + manifest.sampleFile() + " for " + manifest.name());
            }
            UUID counterparty = null;
            if (manifest.counterpartyCode() != null) {
                counterparty = parties.findByCode(manifest.counterpartyCode())
                        .orElseThrow(() -> new IllegalArgumentException("Template " + manifest.name()
                                + " names party " + manifest.counterpartyCode() + ", which the tenant does not have"))
                        .id();
            }
            installed.add(intake.installActiveTemplate(new IntakeApi.TemplateInstall(manifest.name(), manifest.kind(),
                    counterparty, TemplateDslCodec.write(manifest.dsl()), manifest.sampleFile(), sample)));
        }
        installed.addAll(installBuiltInTemplates());
        return installed;
    }

    @Override
    @Transactional
    public List<IntakeApi.InstalledTemplate> installBuiltInTemplates() {
        List<IntakeApi.InstalledTemplate> installed = new ArrayList<>();
        for (TemplateManifest manifest : builtIns()) {
            String resource = "intake/templates/samples/" + manifest.sampleFile();
            byte[] sample;
            try (InputStream in = IntakeSeed.class.getClassLoader().getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IllegalStateException("Missing sample " + resource);
                }
                sample = in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            installed.add(intake.installActiveTemplate(new IntakeApi.TemplateInstall(manifest.name(), manifest.kind(),
                    null, TemplateDslCodec.write(manifest.dsl()), manifest.sampleFile(), sample)));
        }
        return installed;
    }
}

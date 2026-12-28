package app.mizan;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import app.mizan.ai.AiGateway;
import app.mizan.ai.ConditionalOnAiEnabled;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

/** The AI boundary (r3.md 7.1): the model proposes from two packages only, and every AI bean disappears under off. */
class AiBoundaryArchitectureTest {

    private static final String AI = "app.mizan.ai..";
    private static final String[] FEATURES = {"app.mizan.intake.ai..", "app.mizan.banking.ai.."};
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS).importPackages("app.mizan");

    @Test
    void onlyTheTwoFeatureServicesCallTheGateway() {
        noClasses().that().resideOutsideOfPackage(AI)
                .and().doNotHaveFullyQualifiedName("app.mizan.intake.ai.TemplateDraftService")
                .and().doNotHaveFullyQualifiedName("app.mizan.banking.ai.MatchSuggestionService")
                .should().accessClassesThat().areAssignableTo(AiGateway.class).check(CLASSES);
    }

    @Test
    void onlyTheFeaturePackagesDependOnTheAiModule() {
        noClasses().that().resideOutsideOfPackages(AI, FEATURES[0], FEATURES[1])
                .should().dependOnClassesThat().resideInAPackage(AI).check(CLASSES);
    }

    @Test
    void theFeaturePackagesNeverTouchTheLedger() {
        noClasses().that().resideInAnyPackage(FEATURES)
                .should().dependOnClassesThat().resideInAPackage("app.mizan.ledger..").allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    void onlyTheLiveAdapterKnowsTheSdk() {
        noClasses().that().resideOutsideOfPackage("app.mizan.ai.live..")
                .should().dependOnClassesThat().resideInAPackage("com.anthropic..").check(CLASSES);
    }

    @Test
    void theAiModuleDependsOnThePlatformOnly() {
        noClasses().that().resideInAPackage(AI)
                .should().dependOnClassesThat(resideInAPackage("app.mizan..")
                        .and(com.tngtech.archunit.base.DescribedPredicate.not(resideInAPackage(AI)))
                        .and(com.tngtech.archunit.base.DescribedPredicate.not(resideInAPackage("app.mizan.platform.."))))
                .check(CLASSES);
    }

    @Test
    void everyAiBeanIsConditional() {
        classes().that().resideInAnyPackage(AI, FEATURES[0], FEATURES[1])
                .and().areNotAnnotations()
                .and().areMetaAnnotatedWith(Component.class).or().areAnnotatedWith(Configuration.class)
                .and().resideInAnyPackage(AI, FEATURES[0], FEATURES[1])
                .should().beAnnotatedWith(ConditionalOnAiEnabled.class).check(CLASSES);
    }

    @Test
    void featuresCannotTellLiveFromMock() {
        for (String name : new String[] {"app.mizan.ai.AiMode", "app.mizan.ai.live.ClaudeAiGateway",
                "app.mizan.ai.mock.MockAiGateway"}) {
            noClasses().that().resideOutsideOfPackage(AI)
                    .should().dependOnClassesThat().haveFullyQualifiedName(name).check(CLASSES);
        }
    }
}

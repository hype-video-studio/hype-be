package com.trendswhat.hypebe;

import java.util.List;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchitectureTest {
	private static final JavaClasses application = new ClassFileImporter()
			.importUrl(HypeBeApplication.class.getProtectionDomain().getCodeSource().getLocation());

	@ParameterizedTest
	@ValueSource(strings = {"auth", "flow", "project", "studio", "editor", "generation", "production", "youtube"})
	void eachDomainImplementsAllFiveLayers(String domain) {
		var prefix = HypeBeApplication.class.getPackageName() + "." + domain + ".";
		for (var layer : List.of("controller", "service", "repository", "domain", "dto")) {
			var name = prefix + layer;
			assertTrue(application.containPackage(name) && !application.getPackage(name).getClasses().isEmpty(), name);
		}
	}

	@Test
	void componentsLiveInTheirDomainLayer() {
		var prefix = HypeBeApplication.class.getPackageName() + ".*.";
		classes().that().areAnnotatedWith(RestController.class)
				.should().resideInAPackage(prefix + "controller..").check(application);
		classes().that().areAnnotatedWith(Service.class)
				.should().resideInAPackage(prefix + "service..").check(application);
		classes().that().areAnnotatedWith(Repository.class)
				.should().resideInAPackage(prefix + "repository..").check(application);
	}

	@Test
	void controllersUseServicesAndModelsStayIndependent() {
		layeredArchitecture().consideringOnlyDependenciesInLayers()
				.layer("Controller").definedBy("..controller..")
				.layer("Service").definedBy("..service..")
				.layer("Repository").definedBy("..repository..")
				.layer("Domain").definedBy("..domain..")
				.layer("DTO").definedBy("..dto..")
				.whereLayer("Controller").mayNotBeAccessedByAnyLayer()
				.whereLayer("Service").mayOnlyBeAccessedByLayers("Controller")
				.whereLayer("Repository").mayOnlyBeAccessedByLayers("Service")
				.whereLayer("DTO").mayOnlyBeAccessedByLayers("Controller", "Service")
				.check(application);
	}

	@Test
	void businessRulesAndPersistenceDoNotChooseHttpResponses() {
		noClasses().that().resideInAnyPackage("..domain..", "..repository..", "..service..", "..dto..")
				.should().dependOnClassesThat().areAssignableTo(ResponseStatusException.class).check(application);
		noClasses().that().resideInAnyPackage("..domain..", "..repository..")
				.should().dependOnClassesThat().resideInAnyPackage(
						"org.springframework.http..", "org.springframework.web..", "jakarta.servlet..")
				.check(application);
	}

	@Test
	void domainQueriesUseMyBatisMappers() {
		classes().that().areAnnotatedWith(Mapper.class)
				.should().beInterfaces().andShould().resideInAPackage("..repository..").check(application);
		noClasses().should().dependOnClassesThat()
				.resideInAnyPackage("org.springframework.jdbc.core..").check(application);
	}

	@Test
	void onlyRepositoriesAccessPersistence() {
		noClasses().that().resideOutsideOfPackage("..repository..")
				.should().dependOnClassesThat().resideInAnyPackage("java.sql..", "org.springframework.jdbc..", "org.apache.ibatis..")
				.check(application);
	}
}

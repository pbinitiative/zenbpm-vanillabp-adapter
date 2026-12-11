/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Adapted for zenbpm-vanillabp-adapter from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpmadapter.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.CoverageGate;
import io.vanillabp.integration.test.utils.PublishedPoms;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the POMs of this repository hand an application: no tool which only translates our
 * source, and no property name where a version belongs.
 * <p>
 * Lombok and the processors of Spring Boot and Quarkus are read while javac runs and have
 * nothing left to do once the class file exists. An application asked for a workflow
 * engine, not for them, and every jar it did not ask for is one more thing to scan, to
 * ship and to answer a CVE report about. The scope which says that is {@code provided}:
 * it puts the jar on our own compile path and hands it to nobody.
 * <p>
 * The second check is about the versions in those POMs. A version written as
 * {@code ${some.version}} resolves in our own build, where the POM holding the value is in
 * the reactor. It stops resolving for a consumer the day that POM stops defining the
 * property, and a timestamped snapshot cannot hold on to the parent build it went out
 * with: the consumer reads the newest build of that parent.
 * <p>
 * What the checks know sits in {@link PublishedPoms} of the platform's module 'test-utils'.
 * Every repository of VanillaBP can make these mistakes and they all make them in the same
 * way, so the rules live in one place and each repository calls them. A copy per repository
 * drifts, and the worth of these checks is that they still run in two years. This test is
 * the caller which names the file this repository publishes and the tools of this build.
 * <p>
 * This repository publishes through the flatten plugin, so both checks read the flattened
 * file. That file is what an application really resolves: a scope which stands only in a
 * dependencyManagement is already written into the declaration there, test dependencies
 * are gone. The source POM shows none of that.
 * <p>
 * The flatten plugin publishes a POM with no parent, no properties and no
 * dependencyManagement, and writes a resolved value wherever a module wrote a property
 * name. What survives flattening is a property NOBODY defines: Maven leaves such a name in
 * the model as the text it is, the flattened file carries it, and a consumer is handed it
 * as the version. A misspelled name ends that way, and this is the check which reads it
 * before a user does.
 * <p>
 * They are gates in the module which already gates this repository as a whole, and that
 * module is the last of the reactor. So they read what every other module has published by
 * then.
 */
@ExtendWith(SuppressOutputExtension.class)
class PublishedPomsTest {

    /**
     * The tools of this build, each as {@code groupId:artifactId}. A tool this repository
     * starts using belongs in this list, because nothing else knows that it is one. The
     * list names more than the build uses today so that the usual next one is covered as
     * well.
     */
    private static final Path ROOT = CoverageGate.repositoryRoot("coverage.repository.root");

    /** What a published POM holds for this build alone, and never for an application. */
    private static final Pattern FOR_THIS_BUILD_ALONE = Pattern.compile(
            "<(repositories|pluginRepositories|profiles)>");

    /**
     * What Maven Central asks a POM for, see decision 75 in the repository's DECISIONS.md, each field
     * as it stands in a POM.
     */
    private static final Map<String, Pattern> ASKED_FOR_BY_MAVEN_CENTRAL = Map
            .of(
                    "name", Pattern.compile("(?m)^  <name>[^<]+</name>"),
                    "description", Pattern.compile("(?m)^  <description>[^<]+</description>"),
                    "url", Pattern.compile("(?m)^  <url>[^<]+</url>"),
                    "licenses", Pattern.compile("(?s)<license>\\s*<name>[^<]+</name>\\s*<url>[^<]+</url>"),
                    "developers", Pattern.compile("(?s)<developer>.*?<name>[^<]+</name>.*?</developer>"),
                    "scm", Pattern.compile("(?s)<connection>[^<]+</connection>\\s*<developerConnection>[^<]+<"));

    private static final Set<String> TOOLS_OF_THIS_BUILD = Set
            .of(
                    "org.projectlombok:lombok",
                    "io.quarkus:quarkus-extension-processor",
                    "org.springframework.boot:spring-boot-autoconfigure-processor",
                    "org.mapstruct:mapstruct-processor",
                    "io.vanillabp:vanillabp-mapstruct-fluent-accessors");

    @Test
    @DisplayName("no POM of this repository hands an application a tool of the build")
    void noPomHandsAnApplicationAToolOfTheBuild() {
        PublishedPoms
                .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
                .handAnApplicationNoToolOfTheBuild(TOOLS_OF_THIS_BUILD);
    }

    @Test
    @DisplayName("no POM of this repository hands an application a property instead of a value")
    void noPomHandsAnApplicationAPropertyInsteadOfAValue() {
        PublishedPoms
                .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
                .handAnApplicationNoPropertyInsteadOfAValue();
    }

    /**
     * The flatten plugin keeps the repositories of a POM in the published one, and without its
     * setting <code>profiles</code> it keeps the profiles too. The root POM names the snapshot
     * repository of Maven Central in a profile, for a build against a snapshot of VanillaBP (see
     * decision 72 in the repository's DECISIONS.md). A published POM which named it would make every
     * application look there as well.
     */
    @Test
    @DisplayName("no POM of this repository hands an application a repository or a profile")
    void noPomHandsAnApplicationARepositoryOrAProfile() throws IOException {
        final var handingOn = new TreeSet<String>();
        for (final var pom : flattenedPoms()) {
            if (FOR_THIS_BUILD_ALONE
                    .matcher(Files.readString(pom))
                    .find()) {
                handingOn.add(ROOT
                        .relativize(pom)
                        .toString());
            }
        }
        assertEquals(Set.of(), handingOn, """
                These published POMs name a repository or a profile. An application which uses the \
                adapter reads VanillaBP's release from Maven Central alone. Keep repositories in the \
                root POM's profile 'vanillabp-snapshots', and '<profiles>remove</profiles>' in the \
                'pomElements' of the flatten plugin.""");
    }

    /**
     * Maven Central refuses a release one of whose POMs lacks a field it asks for, and says so only
     * once the tag is pushed and the release approved.
     */
    @Test
    @DisplayName("every published POM says what Maven Central asks for")
    void everyPublishedPomSaysWhatMavenCentralAsksFor() throws IOException {
        final var lacking = new TreeSet<String>();
        var published = 0;
        for (final var pom : flattenedPoms()) {
            if (isNotPublished(pom.getParent())) {
                continue;
            }
            published++;
            final var content = Files.readString(pom);
            // the fields of the project itself, which stand before its dependencies
            final var project = content.substring(0, content.contains("<dependencies>")
                    ? content.indexOf("<dependencies>")
                    : content.length());
            for (final var field : ASKED_FOR_BY_MAVEN_CENTRAL.entrySet()) {
                if (!field
                        .getValue()
                        .matcher(project)
                        .find()) {
                    lacking.add("%s: %s".formatted(ROOT.relativize(pom), field.getKey()));
                }
            }
        }
        assertEquals(5, published, "the parent, the core, Spring Boot and the two Quarkus modules are published");
        assertEquals(Set.of(), lacking, """
                These published POMs lack a field, so Maven Central would refuse the release. A module names \
                its own <name> and <description>, and the root POM the rest.""");
    }

    /** A module is not published where its POM says so, or the one of the aggregator around it. */
    private static boolean isNotPublished(final Path module) throws IOException {
        for (final var directory : module.equals(ROOT) ? List.of(module) : List.of(module, module.getParent())) {
            final var pom = directory.resolve("pom.xml");
            if (Files.exists(pom) && Files
                    .readString(pom)
                    .contains("<maven.deploy.skip>true</maven.deploy.skip>")) {
                return true;
            }
        }
        return false;
    }

    /** The POMs the flatten plugin wrote for this reactor. */
    private static List<Path> flattenedPoms() throws IOException {
        final List<Path> flattened;
        try (var files = Files.walk(ROOT)) {
            flattened = files
                    .filter(path -> path.endsWith(PublishedPoms.THE_FLATTENED_POM) && !ROOT
                            .relativize(path)
                            .toString()
                            .matches("(.*/)?(target|examples|node_modules)/.*"))
                    .toList();
        }
        assertTrue(flattened.contains(ROOT.resolve(PublishedPoms.THE_FLATTENED_POM)), """
                The build has flattened no POM of the root. This test reads what the reactor wrote \
                before it, so run it at the end of the whole build.""");
        return flattened;
    }

}

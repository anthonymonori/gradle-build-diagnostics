package me.monori.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.jvm.tasks.Jar

class PublishingConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("maven-publish")
        val publishing = extensions.getByType(PublishingExtension::class.java)
        publishing.publications.withType(MavenPublication::class.java).configureEach { publication ->
            publication.pom.licenses { licenses ->
                licenses.license { license ->
                    license.name.set("MIT License")
                    license.url.set("https://opensource.org/license/mit/")
                    license.distribution.set("repo")
                }
            }
        }
        // The standard Javadoc task has no sources in a Kotlin-only plugin.
        tasks.withType(Jar::class.java).matching { it.name == "javadocJar" }.configureEach { jar ->
            jar.dependsOn("dokkaGenerate")
            jar.from(layout.buildDirectory.dir("docs/kdoc"))
        }
        tasks.withType(Jar::class.java).configureEach { jar ->
            jar.from(layout.projectDirectory.file("LICENSE")) { it.into("META-INF") }
        }
    }
}

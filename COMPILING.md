# Compiling OTG-Flow

OTG-Flow uses **Gradle 8.14.3** and **ForgeGradle 6.0.44** and targets **Java 8 bytecode** for Minecraft 1.12.2 (compatible with both Minecraft Forge and Cleanroom runtimes on Java 8 through 25). The legacy Bukkit/Spigot subproject and Gradle 4 tasks (`setupDecompWorkspace`, `createreleasejar`) have been removed.

## Prerequisites

Install **JDK 21** (recommended for running Gradle 8.14 + ForgeGradle 6) and make sure `JAVA_HOME` points to it before building.

## Building the Fat Jar

Always invoke Gradle from the **repository root**, not inside `:forge`: running `:forge:build` alone does not repack the shaded root fat jar.

```bash
./gradlew build --no-daemon
```

The distributable jar is output at:

```text
build/libs/OTG-Flow-1.12.2-v9.7.3V.jar
```

It should be roughly **3.8 MB** because it shades the `:common` module and runtime dependencies alongside `:forge`.

## Importing into an IDE

Import the repository root as a Gradle project using JDK 21 for the Gradle JVM. Access transformer rules live in `platforms/forge/src/main/resources/META-INF/openterraingenerator_at.cfg`.

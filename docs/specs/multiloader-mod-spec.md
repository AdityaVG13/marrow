# BloodShaders Multi-Loader Mod Specification

Status: build-ready specification. Target: Minecraft 1.21.1, Java 21, Gradle 8.10.2. Output root: `mod/`.
All Java code lives under `com.bloodshaders.*`. The common core has zero Minecraft or loader dependencies.

## 1. Goals and hard rules

- Ship four loader artifacts from one Gradle multi-project build: NeoForge (priority #1, live-tested on Apple Silicon M4), Fabric (also works on Quilt), Forge, and a Paper server-side companion plugin.
- Put all Minecraft-independent logic in `mod/common`: native/CLI compiler bridge, pack metadata/registry, hot reloader, config, stats, Iris reflection bridge, benchmark recorder/options, and JSON helpers.
- Never add Iris as a compile dependency anywhere. Iris is reached only through reflection in `com.bloodshaders.core.IrisReflectionBridge`.
- Do not bundle LWJGL in the mod jars. LWJGL 3.3.3 is supplied by Minecraft at runtime. The Paper plugin must never load LWJGL, `BloodCompilerBridge`, or GL classes.
- Missing Blood compiler, missing native library, missing Iris, and missing active pack are normal runtime states. None may prevent the mod from loading or opening the screen.
- `mod/` output is governed by the repository `.gitignore`. Add `mod/*/run/` and `mod/*/run-data/` to the root `.gitignore` when implementing; never commit run directories, jars, or native binaries.
- Gradle is always invoked with `/Users/hona/repos/blood-shaders/.toolchain/gradle/bin/gradle`. If a developer manually invokes the Blood compiler during development, always pass `--db /private/var/folders/03/20xrzc8x10gg_bydrngzs3c40000gn/T/opencode/blood-db-<label>`.

## 2. Directory layout

```
mod/
  settings.gradle
  build.gradle
  gradle.properties
  common/
    build.gradle
    src/main/java/com/bloodshaders/core/
      BenchOptions.java
      BloodCompilerBridge.java
      BloodConfig.java
      BloodHotReloader.java
      BloodJson.java
      BloodPackInfo.java
      BloodPackRegistry.java
      BloodShadersConstants.java
      BloodStats.java
      FrameBenchRecorder.java
      IrisReflectionBridge.java
      ServerPackPayload.java
  neoforge/
    build.gradle
    src/main/java/com/bloodshaders/neoforge/
      BloodShadersNeoForge.java
      NeoForgeBloodRuntime.java
      bench/BenchDriver.java
      bench/BenchPhase.java
      bench/WorldAutoCreator.java
      client/BloodHudOverlay.java
      client/BloodShaderScreen.java
      client/NeoForgeGameEvents.java
      client/NeoForgeModEvents.java
      client/StandalonePostPass.java
      command/BloodShaderCommand.java
    src/main/resources/
      META-INF/neoforge.mods.toml
      pack.mcmeta
      assets/bloodshaders/lang/en_us.json
  fabric/
    build.gradle
    src/main/java/com/bloodshaders/fabric/
      BloodShadersFabricClient.java
      FabricBloodRuntime.java
      bench/FabricBenchDriver.java
      client/BloodHudOverlay.java
      client/BloodShaderScreen.java
      client/FabricEvents.java
      client/FabricKeybinds.java
      client/StandalonePostPass.java
      command/BloodShaderCommand.java
    src/main/resources/
      fabric.mod.json
      assets/bloodshaders/lang/en_us.json
  forge/
    build.gradle
    src/main/java/com/bloodshaders/forge/
      BloodShadersForge.java
      ForgeBloodRuntime.java
      bench/ForgeBenchDriver.java
      client/BloodHudOverlay.java
      client/BloodShaderScreen.java
      client/ForgeEvents.java
      client/ForgeKeyMappings.java
      client/StandalonePostPass.java
      command/BloodShaderCommand.java
    src/main/resources/
      META-INF/mods.toml
      pack.mcmeta
      assets/bloodshaders/lang/en_us.json
  paper/
    build.gradle
    src/main/java/com/bloodshaders/paper/
      BloodShadersPaperPlugin.java
      PaperConfig.java
      command/BloodShaderCommand.java
      net/ServerPackAdvertiser.java
    src/main/resources/
      plugin.yml
      config.yml
```

The client classes in `neoforge`, `fabric`, and `forge` intentionally have the same simple names inside different packages. `mod/common` must not reference `net.minecraft.*`, `net.neoforged.*`, `net.minecraftforge.*`, `net.fabricmc.*`, or Iris types.

## 3. Gradle build

### 3.1 Root files

`mod/settings.gradle`:

```groovy
pluginManagement {
    repositories {
        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }
        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }
        maven { name = 'MinecraftForge'; url = 'https://maven.minecraftforge.net/' }
        maven { name = 'PaperMC'; url = 'https://repo.papermc.io/repository/maven-public/' }
        gradlePluginPortal()
    }
}
rootProject.name = 'bloodshaders-mod'
include 'common', 'neoforge', 'fabric', 'forge', 'paper'
```

`mod/gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx3G
org.gradle.parallel=true
org.gradle.daemon=false
mod_version=0.1.0
minecraft_version=1.21.1
neo_version=21.1.222
neo_moddev_version=2.0.107
loom_version=1.8.9
fabric_loader_version=0.16.10
fabric_api_version=0.115.0+1.21.1
forge_version=1.21.1-52.0.3
forge_loader_range=[52,)
paper_api_version=1.21.1-R0.1-SNAPSHOT
```

`mod/build.gradle`:

```groovy
plugins { id 'base' }

allprojects {
    group = 'com.bloodshaders'
    version = findProperty('mod_version')
    repositories {
        mavenCentral()
        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }
        maven { name = 'NeoForged'; url = 'https://maven.neoforged.net/releases' }
        maven { name = 'MinecraftForge'; url = 'https://maven.minecraftforge.net/' }
        maven { name = 'PaperMC'; url = 'https://repo.papermc.io/repository/maven-public/' }
    }
}

subprojects {
    apply plugin: 'java'
    java {
        toolchain { languageVersion = JavaLanguageVersion.of(21) }
    }
    tasks.withType(JavaCompile).configureEach {
        options.encoding = 'UTF-8'
        options.release = 21
    }
}
```

`mod/common/build.gradle`:

```groovy
dependencies {
    // Supplied by Minecraft at runtime. Only BloodCompilerBridge touches these types.
    compileOnly 'org.lwjgl:lwjgl:3.3.3'
}
jar { archiveBaseName = 'bloodshaders-common' }
```

Every loader module embeds the common classes directly into its final jar because common has no external runtime dependencies:

```groovy
dependencies { implementation project(':common') }
jar { from(project(':common').sourceSets.main.output) }
```

Do not use shadow relocation. Do not relocate `com.bloodshaders.*`.

### 3.2 NeoForge (`mod/neoforge/build.gradle`)

Uses ModDevGradle, NeoForge `21.1.222`, official Mojang mappings supplied by the plugin.

```groovy
plugins {
    id 'net.neoforged.moddev' version "${neo_moddev_version}"
}

neoForge {
    version = neo_version
    runs {
        client {
            client()
            systemProperty 'bloodshaders.bench', System.getProperty('bloodshaders.bench', 'false')
            ['pack', 'profile', 'irisPack', 'frames', 'warmup', 'out', 'screenshot',
             'quit', 'autoWorld', 'samples', 'timeoutSeconds', 'settleFrames', 'worldName'].each { key ->
                def value = System.getProperty("bloodshaders.bench.${key}")
                if (value != null) systemProperty "bloodshaders.bench.${key}", value
            }
        }
    }
    mods {
        bloodshaders { sourceSet sourceSets.main }
    }
}

dependencies { implementation project(':common') }

jar {
    archiveBaseName = 'bloodshaders-neoforge'
    from(project(':common').sourceSets.main.output)
}
```

Run command example:

```sh
cd /Users/hona/repos/blood-shaders/mod
../.toolchain/gradle/bin/gradle :neoforge:runClient \
  -Dbloodshaders.bench=true -Dbloodshaders.bench.pack=blood-rain \
  -Dbloodshaders.bench.autoWorld=true -Dbloodshaders.bench.quit=true \
  -Dbloodshaders.bench.frames=600 -Dbloodshaders.bench.warmup=120 \
  -Dbloodshaders.bench.out=/abs/path/bench.json -Dbloodshaders.bench.screenshot=/abs/path/bench.png
```

Resources:

- `META-INF/neoforge.mods.toml`: `modLoader="javafml"`, `loaderVersion="[4,)"`, `license="MIT"`, `[[mods]] modId="bloodshaders"`, `version="0.1.0"`, display name `BloodShaders`. Dependencies: `neoforge` type `required` `[21.1.222,)` side `CLIENT`; `minecraft` type `required` `[1.21.1,1.22)` side `BOTH`; `iris` type `optional` `[0,)` ordering `AFTER` side `CLIENT`.
- `pack.mcmeta`: `{"pack":{"pack_format":34,"description":"BloodShaders resources"}}`.
- `assets/bloodshaders/lang/en_us.json`: keys `key.categories.bloodshaders`, `key.bloodshaders.open`, `key.bloodshaders.toggle`, `key.bloodshaders.reload`, `screen.bloodshaders.title`, `screen.bloodshaders.apply`, `screen.bloodshaders.reload`, `screen.bloodshaders.enabled`, `screen.bloodshaders.hud`, `screen.bloodshaders.done`, `screen.bloodshaders.noPacks`, `command.bloodshaders.*`.

### 3.3 Fabric (`mod/fabric/build.gradle`)

Fabric Loom `1.8.9` (must stay >= 1.8), official Mojang mappings so client source names match NeoForge/Forge. Quilt runs the same jar because `fabric.mod.json` and Fabric API are used.

```groovy
plugins {
    id 'fabric-loom' version "${loom_version}"
}

base { archivesName = 'bloodshaders-fabric' }

dependencies {
    minecraft "com.mojang:minecraft:${minecraft_version}"
    mappings loom.officialMojangMappings()
    modImplementation "net.fabricmc:fabric-loader:${fabric_loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${fabric_api_version}"
    implementation project(':common')
}

loom {
    runs {
        client {
            client()
            vmArg "-Dbloodshaders.bench=${System.getProperty('bloodshaders.bench', 'false')}"
            ['pack', 'profile', 'irisPack', 'frames', 'warmup', 'out', 'screenshot',
             'quit', 'autoWorld', 'samples', 'timeoutSeconds', 'settleFrames', 'worldName'].each { key ->
                def value = System.getProperty("bloodshaders.bench.${key}")
                if (value != null) vmArg "-Dbloodshaders.bench.${key}=${value}"
            }
        }
    }
}

processResources {
    inputs.property 'version', project.version
    filesMatching('fabric.mod.json') { expand version: project.version }
}

jar { from(project(':common').sourceSets.main.output) }
```

`src/main/resources/fabric.mod.json`: `schemaVersion: 1`, `id: "bloodshaders"`, `version: "${version}"`, `environment: "client"`, entrypoint `client: ["com.bloodshaders.fabric.BloodShadersFabricClient"]`, `depends: {"fabricloader": ">=0.16.10", "minecraft": "~1.21.1", "java": ">=21", "fabric-api": "*"}`, `recommends: {"iris": ">=1.7.0"}`. No mixin entry is needed.

### 3.4 Forge (`mod/forge/build.gradle`)

ForgeGradle 6, Forge `1.21.1-52.0.3` (any 52.x patch is accepted at runtime by `[52,)`), official mappings.

```groovy
plugins {
    id 'net.minecraftforge.gradle' version '[6.0.36,6.2)'
}

base { archivesName = 'bloodshaders-forge' }

minecraft {
    mappings channel: 'official', version: minecraft_version
    copyIdeResources = true
    runs {
        client {
            workingDirectory project.file('run')
            property 'forge.logging.markers', 'REGISTRIES'
            property 'forge.logging.console.level', 'debug'
            mods { bloodshaders { source sourceSets.main } }
            def bench = System.getProperty('bloodshaders.bench')
            if (bench != null) jvmArg "-Dbloodshaders.bench=${bench}"
            ['pack', 'profile', 'irisPack', 'frames', 'warmup', 'out', 'screenshot',
             'quit', 'autoWorld', 'samples', 'timeoutSeconds', 'settleFrames', 'worldName'].each { key ->
                def value = System.getProperty("bloodshaders.bench.${key}")
                if (value != null) jvmArg "-Dbloodshaders.bench.${key}=${value}"
            }
        }
    }
}

dependencies {
    minecraft "net.minecraftforge:forge:${forge_version}"
    implementation project(':common')
}

jar {
    manifest {
        attributes(
            'Specification-Title': 'bloodshaders',
            'Specification-Vendor': 'BloodShaders',
            'Specification-Version': '1',
            'Implementation-Title': project.name,
            'Implementation-Version': project.version,
            'Implementation-Vendor': 'BloodShaders'
        )
    }
    from(project(':common').sourceSets.main.output)
}
```

`src/main/resources/META-INF/mods.toml`: `modLoader="javafml"`, `loaderVersion="[52,)"`, `license="MIT"`, `[[mods]] modId="bloodshaders"`, version `0.1.0`. Dependencies: `forge` `mandatory=true` `[52,)` side `CLIENT`; `minecraft` `mandatory=true` `[1.21.1,1.22)` side `BOTH`; `iris` `mandatory=false` `[0,)` ordering `AFTER` side `CLIENT`. Include the same `pack.mcmeta` and `en_us.json` as NeoForge.

### 3.5 Paper (`mod/paper/build.gradle`)

```groovy
dependencies {
    compileOnly "io.papermc.paper:paper-api:${paper_api_version}"
    implementation project(':common')
}

processResources {
    inputs.property 'version', project.version
    filesMatching('plugin.yml') { expand version: project.version }
}

jar {
    archiveBaseName = 'BloodShaders'
    from(project(':common').sourceSets.main.output)
}
```

Resources: `plugin.yml` with `name: BloodShaders`, `version: '${version}'`, `main: com.bloodshaders.paper.BloodShadersPaperPlugin`, `api-version: '1.21'`, command `bloodshader` (permission `bloodshaders.admin`, usage `/bloodshader <status|recommend|advertise|reload>`), and permission `bloodshaders.admin` default `op`. Default `config.yml`:

```yaml
recommended-pack:
  id: ""
  name: ""
  url: ""
  sha256: ""
advertise-on-join: true
advertise-delay-ticks: 20
```

## 4. Common core (`com.bloodshaders.core`)

All classes are public and final unless noted. Common uses only the JDK, except `BloodCompilerBridge`, which references LWJGL `org.lwjgl.system.*` classes only inside its native code path.

### 4.1 `BloodShadersConstants`

```java
public final class BloodShadersConstants {
    public static final String MOD_ID = "bloodshaders";
    public static final String MOD_NAME = "BloodShaders";
    public static final String VERSION = "0.1.0";
    public static final int PACK_FORMAT = 1;
    public static final int NATIVE_ABI = 1;
    public static final String PACK_CHANNEL = "bloodshaders:pack";
    public static final String LOG_PREFIX = "[BloodShaders] ";
    public static final System.Logger LOG = System.getLogger("bloodshaders");
}
```

Log messages are prefixed with `[BloodShaders]`. Never log full shader source on every frame.

### 4.2 `BloodJson`

Dependency-free JSON helper so common never pulls Gson.

- `public static Object parse(String json) throws IllegalArgumentException`: returns `Map<String,Object>` (insertion ordered), `List<Object>`, `String`, `Double`, `Boolean`, or `null`. Reject trailing non-whitespace. Support standard escapes and `\uXXXX`.
- `public static String stringify(Object value)`: compact JSON with deterministic map iteration order and correct escaping of `"`, `\`, and control characters. Non-finite floating values become `null`.
- Convenience helpers: `asMap(Object)`, `asList(Object)`, `asString(Object, String fallback)`, `asDouble(Object, double fallback)`, `asInt(Object, int fallback)`, `asBoolean(Object, boolean fallback)`.

### 4.3 Pack format and `BloodPackInfo`

A Blood pack is a directory or zip containing `pack.json` at its root (zips may instead have one enclosing top-level directory). `pack.json`:

```json
{
  "spec": "bloodshaders.pack/1",
  "id": "blood-rain",
  "name": "Blood Rain",
  "version": "1.0.0",
  "author": "BloodShaders",
  "description": "Crimson rain post effect",
  "apiVersion": 1,
  "mcVersion": "1.21.1",
  "entry": "shaders/post.blood",
  "glsl": "glsl/post.frag",
  "uniforms": { "intensity": 0.8 },
  "profiles": {
    "low":  { "uniforms": { "intensity": 0.4 } },
    "high": { "uniforms": { "intensity": 1.0 } }
  }
}
```

Rules:

- `spec` must equal `"bloodshaders.pack/1"` and `apiVersion` must equal `1`.
- `id` matches `[a-z0-9][a-z0-9_-]{0,63}`, is lowercased, and is the registry key.
- Required: `spec`, `id`, `name`, `version`, `apiVersion`, `entry`. `author`, `description`, `mcVersion`, `glsl`, `uniforms`, and `profiles` are optional. `mcVersion` defaults to `1.21.1`.
- `entry` and `glsl` are relative paths inside the pack root. Reject absolute paths, `..`, and symlinks that escape the root.
- `uniforms` maps sanitized uniform keys to finite doubles. `profiles` maps profile names to objects with an optional `uniforms` object.
- Zip archives are inspected before extraction: reject entries with absolute paths or `..`, more than 4096 entries, more than 64 MiB uncompressed total, or single entries over 16 MiB. Extract to a staging directory under `<configDir>/bloodshaders/cache/extracted/<sanitized-zip-name>/` and replace atomically when the zip mtime or size changes.
- Pack zip files use extension `.zip` and are only considered packs when they contain `pack.json`; ordinary Iris shaderpacks are ignored by the registry.

`BloodPackInfo` is an immutable record:

```java
public record BloodPackInfo(
    String id, String name, String version, String author, String description,
    int apiVersion, String mcVersion, String entry, String fragmentShader,
    Map<String, Double> uniforms,
    Map<String, Map<String, Double>> profiles,
    Path root, boolean archive, long discoveredAtMillis
) {
    public static final String MANIFEST = "pack.json";
    public static final int SUPPORTED_API = 1;

    public static BloodPackInfo fromDirectory(Path packRoot) throws IOException;

    // Merge order: pack uniforms, then profile uniforms (when profile != "default" and present),
    // then config.uniformOverrides.
    public Map<String, Double> effectiveUniforms(BloodConfig config, String profile);

    // True when <compiledDir>/<id>/fullscreen.frag and fullscreen.vert both exist.
    public boolean hasCompiledGlsl(Path compiledDir);

    // "u_" + lowercase key with every character outside [a-z0-9_] replaced by '_'.
    public static String uniformName(String key);
}
```

`uniformName("intensity")` returns `u_intensity`; `uniformName("rain-speed")` returns `u_rain_speed`.

### 4.4 `BloodConfig`

JSON config at `<configDir>/bloodshaders/config.json`, default `<gameDir>/config/bloodshaders/config.json` for mod loaders. It is stored as one pretty-printed JSON object. Unknown keys are ignored; invalid values fall back to defaults. Saves are atomic (write `config.json.tmp` in the same directory, then `Files.move` with `REPLACE_EXISTING` and `ATOMIC_MOVE`, falling back to non-atomic replace).

```java
public final class BloodConfig {
    public enum IrisMode { AUTO, DISABLED, REQUIRED }
    public enum HudCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    public boolean enabled = true;
    public String activePack = "";
    public IrisMode irisMode = IrisMode.AUTO;
    public boolean standalonePass = true;
    public boolean hotReload = true;
    public int watchDebounceMs = 300;
    public boolean showHud = true;
    public HudCorner hudCorner = HudCorner.TOP_LEFT;
    public int hudOffsetX = 8;
    public int hudOffsetY = 8;
    public Map<String, Double> uniformOverrides = new LinkedHashMap<>();

    public BloodConfig(Path file);
    public static BloodConfig load(Path file);
    public void reload();              // re-read file; keep defaults if missing/corrupt
    public void save();                // atomic write; creates parent dirs
    public Path file();
    public double uniform(String key, double fallback);
    public void setUniform(String key, double value);
}
```

Clamp `watchDebounceMs` to `[50, 10000]`, `hudOffsetX/Y` to `[0, 1000]`. JSON keys use the exact field names. `reload()` and `save()` are synchronized.

### 4.5 `BloodPackRegistry`

```java
public final class BloodPackRegistry {
    public BloodPackRegistry(Path configDir, Path shaderpacksDir, BloodConfig config);

    public Path packsDir();       // <configDir>/bloodshaders/packs
    public Path extractedDir();   // <configDir>/bloodshaders/cache/extracted
    public Path compiledDir();    // <configDir>/bloodshaders/compiled

    public List<BloodPackInfo> refresh();             // rescan disk, update map, fire listeners
    public List<BloodPackInfo> packs();               // sorted by display name, then id
    public Optional<BloodPackInfo> find(String id);
    public Optional<BloodPackInfo> active();          // empty if activePack blank or missing
    public boolean setActive(String id);              // "" clears; otherwise must exist; saves config
    public void addListener(Consumer<List<BloodPackInfo>> listener);
    public static String sanitizeId(String raw);
}
```

Scan order and precedence (first wins on duplicate `id`, later duplicates are logged and skipped):

1. Directories and `.zip` files in `<configDir>/bloodshaders/packs/`.
2. Directories and `.zip` files in `<shaderpacksDir>/` that contain `pack.json`.
3. No embedded packs in the first version.

Each candidate is sorted lexicographically before scanning. `refresh()` never throws: unreadable or malformed packs are skipped with a log line. Listener callbacks receive an immutable copy and run on the calling thread. Registry methods are thread-safe (`synchronized` or concurrent collections).

### 4.6 `BloodCompilerBridge`

Combines two interchangeable backends and degrades to `UNAVAILABLE`.

```java
public final class BloodCompilerBridge implements AutoCloseable {
    public enum Backend { NATIVE, CLI, UNAVAILABLE }
    public record Diagnostic(String severity, String file, int line, int column, String message) {}
    public record CompileResult(boolean ok, Backend backend, String message,
                                List<Diagnostic> diagnostics, Path outputDir, long elapsedMillis) {}
    public record ValidateResult(boolean ok, Backend backend, String message,
                                 List<Diagnostic> diagnostics, long elapsedMillis) {}

    public static BloodCompilerBridge create(Path gameDir, Path configDir);
    public Backend backend();
    public boolean available();
    public Path nativePath();          // may be null
    public Path cliPath();             // may be null
    public String compilerVersion();   // "unknown" when unavailable
    public CompileResult compile(BloodPackInfo pack, Path outputDir);
    public ValidateResult validate(BloodPackInfo pack);
    @Override public void close();
}
```

Selection order (property `bloodshaders.backend` = `auto` default, `native`, or `cli`):

1. Native candidate paths: `-Dbloodshaders.native=<path>`, then `<configDir>/bloodshaders/native/libblood_shader.dylib`, then `<gameDir>/bloodshaders/native/libblood_shader.dylib`, then classpath resource `/native/macos-arm64/libblood_shader.dylib` extracted to `<configDir>/bloodshaders/native/libblood_shader.dylib`. On non-macOS use `.so`/`.dll` equivalents with the same lookup.
2. CLI candidate paths: `-Dbloodshaders.cli=<path>`, then env `BLOOD_SHADER_CLI`, then `<configDir>/bloodshaders/bin/blood-shader`, then executable `blood-shader` on `PATH`.
3. `auto` tries native first. Native is accepted only if it loads, exports all three ABI symbols, and `bs_abi_version() == 1`. Otherwise try CLI. If neither is usable, return a bridge with `UNAVAILABLE`; `compile` then returns `ok=false`, message `"Blood compiler unavailable"`, empty diagnostics, and does not throw.

Native ABI (`blood_shader.h`, implemented by the Blood shader package as a `--cdylib` build):

```c
#ifndef BLOOD_SHADER_H
#define BLOOD_SHADER_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
#define BLOOD_SHADER_ABI_VERSION 1
#define BLOOD_SHADER_JSON_CAP 65536
int32_t bs_abi_version(void);
int32_t bs_compile(const char* pack_dir, const char* out_dir, char* out_json);
int32_t bs_validate(const char* pack_dir, char* out_json);
#ifdef __cplusplus
}
#endif
#endif
```

- `out_json` points to a caller buffer of exactly `BLOOD_SHADER_JSON_CAP` bytes. Return value is the JSON byte length excluding the NUL terminator, or a negative value on failure (still write an error JSON object when possible). Always NUL-terminate on non-negative return.
- Native loading uses LWJGL JNI, not `System.load`. Load with `SharedLibrary lib = Library.loadNative(BloodCompilerBridge.class, "bloodshaders", absoluteDylibPath)` (LWJGL treats an absolute third argument as a direct library path). Resolve `long fnAbi = lib.getFunctionAddress("bs_abi_version")`, `fnCompile = ...`, `fnValidate = ...`; throw an internal exception when any address is `0L`. Call `JNI.invokeI(fnAbi)` for the version. For compile use `try (MemoryStack stack = MemoryStack.stackPush())` with `ByteBuffer pack = stack.UTF8(packRoot.toString(), true)`, `out = stack.UTF8(outDir.toString(), true)`, `buf = stack.malloc(BLOOD_SHADER_JSON_CAP)`, then `int n = JNI.invokePPPI(MemoryUtil.memAddress(pack), MemoryUtil.memAddress(out), MemoryUtil.memAddress(buf), fnCompile)`. Validate uses `JNI.invokePPI(packAddr, bufAddr, fnValidate)`. Decode `MemoryUtil.memUTF8(buf, n)` for `n >= 0`; for negative results read up to the first NUL and use it as the error message.
- Native calls are serialized under one private lock. `close()` frees the `SharedLibrary`. Any `Throwable` from loading or calling native code is caught, logged, and converted to a result; after repeated native failures the bridge may mark native unavailable, but the first version keeps trying.
- Compiler JSON exchanged with native and CLI:

```json
{
  "ok": true,
  "version": "0.1.0",
  "message": "ok",
  "outputs": ["fullscreen.vert", "fullscreen.frag", "manifest.json"],
  "diagnostics": [
    { "severity": "error", "file": "shaders/post.blood", "line": 12, "column": 3, "message": "..." }
  ]
}
```

CLI contract (`blood-shader` executable, invoked with `ProcessBuilder`, no shell):

- `blood-shader compile --pack <packRoot> --out <outputDir> --format glsl410 --json`
- `blood-shader validate --pack <packRoot> --json`
- `blood-shader --version` prints `blood-shader <version>` and exits 0.

`compile` creates `outputDir` if needed and writes `fullscreen.vert`, `fullscreen.frag`, and `manifest.json`. Compiled GLSL is `#version 410 core` with the interface from section 4.10. CLI stdout contains exactly one JSON status object. Exit code 0 means `ok=true`; nonzero means `ok=false` and diagnostics explain the error. The bridge merges stderr into stdout via `ProcessBuilder.redirectErrorStream(true)`, waits up to 120 seconds, destroys forcibly on timeout, and treats a nonzero exit or unparsable JSON as `ok=false` with the captured output as the message. Both backends call `Files.createDirectories(outputDir)` first. On success, standalone GLSL is loaded from `outputDir/fullscreen.frag` and `outputDir/fullscreen.vert`.

### 4.7 `BloodHotReloader`

```java
public final class BloodHotReloader implements AutoCloseable {
    public BloodHotReloader(BloodPackRegistry registry, BloodCompilerBridge compiler,
                            BloodConfig config, Path compiledDir);
    public synchronized void start();                       // idempotent
    public synchronized List<ReloadEvent> drainEvents();    // returns and clears queued events
    public void requestReload(String packId);               // manual compile trigger; blank = active pack
    public boolean isRunning();
    @Override public void close();

    public record ReloadEvent(String packId, Path changedPath, boolean ok, boolean compiled,
                              String message, List<Diagnostic> diagnostics, long timestampMillis) {}
}
```

Implementation requirements:

- A daemon thread named `bloodshaders-watch` owns a `java.nio.file.WatchService`. Register `<configDir>/bloodshaders/packs` and `<shaderpacksDir>` when they exist, recursively for directories that contain `pack.json` or are under `packs/`. Use `SensitivityWatchEventModifier.HIGH` on macOS when supported. Register newly created subdirectories while processing events.
- Coalesce all events for `config.watchDebounceMs` (default 300 ms) of quiet time before acting. Identify the enclosing pack root (a `pack.json` location or the changed pack directory), call `registry.refresh()`, then if the pack still exists and the compiler is available call `compiler.compile(pack, compiledDir.resolve(pack.id))`. Queue one `ReloadEvent` with `compiled=true` and `ok=result.ok()`. If the compiler is unavailable, queue `compiled=false, ok=true` with message `"Compiler unavailable; metadata reloaded"`.
- Do not watch `compiledDir` or `extractedDir`; this prevents reload loops. Ignore editor temp files ending in `~`, `.swp`, `.tmp`, or names starting with `.#`.
- `drainEvents()` is called from the client thread on every client tick; GL, Iris, and screens never run on the watcher thread or compile thread. Events carry `packId=""` when a change could not be mapped to one pack.
- `requestReload(packId)` compiles immediately on a separate single-thread daemon executor named `bloodshaders-reload` and queues the result.
- `close()` closes the watch service, interrupts and joins the watchdog thread for up to 1 second, and shuts down the executor. Never call `close()` from the watcher thread.

### 4.8 `BloodStats`

```java
public final class BloodStats {
    public static final int FPS_WINDOW = 600;

    public synchronized void recordFrame(long nanoTimeNanos); // delta from previous call
    public synchronized void recordCompile(boolean ok, long elapsedMillis, String backend, String error);
    public synchronized void recordReload(boolean ok, String packId);
    public synchronized void setActivePack(String id);
    public synchronized void setShaderMode(String mode);       // "IRIS", "STANDALONE", or "OFF"
    public synchronized void setBackend(String backend);
    public synchronized Snapshot snapshot();
    public static String toJson(Snapshot snapshot);

    public record Snapshot(
        long uptimeMillis, long totalFrames, double currentFps,
        double avgFps, double p50Fps, double p95Fps, double p99Fps, double onePercentLowFps,
        double lastFrameMs, double avgFrameMs, double p95FrameMs, double p99FrameMs,
        String activePack, String shaderMode, boolean shaderActive, String backend,
        long compiles, long compileErrors, long reloads, long lastCompileMillis, String lastError
    ) {}
}
```

The rolling FPS window keeps the last `FPS_WINDOW` frame deltas. `currentFps` is `1000 / lastDeltaMs` (0 when unset). `avgFps`, `p50Fps`, `p95Fps`, `p99Fps`, and `onePercentLowFps` use the formulas in section 4.11 over the window. `shaderActive` is true when `shaderMode` is not `OFF`. `lastError` is the empty string when none. All methods are cheap enough for per-frame and per-tick use.

### 4.9 `IrisReflectionBridge` (zero compile-time Iris dependency)

```java
public final class IrisReflectionBridge {
    public record IrisStatus(boolean installed, boolean enabled, boolean packInUse,
                             String currentPack, String version, String message) {
        public boolean active() { return installed && packInUse; }
    }

    public static boolean isInstalled();
    public static IrisStatus status();
    public static Path shaderpacksDirectory(Path gameDir); // <gameDir>/shaderpacks
    public static boolean setEnabled(boolean enabled);
    public static boolean applyInstalledPack(String irisPackName);
    public static boolean installAndActivate(BloodPackInfo pack, Path compiledDir, String irisPackName);
    public static boolean reload();
}
```

Exact reflected API (names verified against the Iris API/config dumps in `docs/ref/iris/`):

- `net.irisshaders.iris.api.v0.IrisApi`: static `getInstance()`, `isShaderPackInUse()`, `getConfig()` returning `net.irisshaders.iris.api.v0.IrisApiConfig` with `areShadersEnabled()` and `setShadersEnabledAndApply(boolean)`.
- `net.irisshaders.iris.Iris`: static `reload()`, static `getCurrentPackName()`, static `getVersion()`, static `getShaderpacksDirectory()`, static `getIrisConfig()` returning `net.irisshaders.iris.config.IrisConfig` with `setShaderPackName(String)`, `setShadersEnabled(boolean)`, `save()` (all no-arg or one-arg methods; look up by name and exact parameter types).

Behavior:

- Resolve classes with `Class.forName(name, false, loader)` using first the thread context class loader, then `IrisReflectionBridge.class.getClassLoader()`. Cache `Class`, `Method`, and `Constructor` objects lazily in volatile fields. Never reference Iris types in signatures, imports, or Gradle dependencies.
- `isInstalled()` is true only when both `IrisApi` and `Iris` resolve. Every reflected invocation catches `Throwable` (including `InvocationTargetException`) and returns `false`, `status().installed=false` with a message, or an empty optional; never propagate.
- `status()`: `isShaderPackInUse()`, config `areShadersEnabled()`, `getCurrentPackName()`, `getVersion()`. When Iris is absent: `new IrisStatus(false, false, false, "", "", "Iris not installed")`.
- `setEnabled(boolean)`: call `IrisApiConfig.setShadersEnabledAndApply(enabled)`. Prefer this API for toggling because it applies immediately.
- `applyInstalledPack(String name)`: on the client thread, call `Iris.getIrisConfig()`, then `setShaderPackName(name)`, `setShadersEnabled(true)`, `save()`, then `Iris.reload()`. If any step except the initial class resolution throws, log and return `false`. Empty or blank names return `false`.
- `installAndActivate(BloodPackInfo pack, Path compiledDir, String irisPackName)`: compute `compiledDir/<pack.id>`. Prefer `<compiled>/iris/` when it exists; otherwise use `<compiled>/` when it contains `shaders/shaders.properties` or `shaders/`; otherwise fall back to `pack.root()` when it contains `shaders/`. Copy that tree recursively to `<shaderpacksDirectory>/<irisPackName>/` (skip when source equals destination; delete stale destination files only inside that target directory; stage to `<irisPackName>.tmp` then move into place). Then call `applyInstalledPack(irisPackName)`. `irisPackName` is sanitized to `[A-Za-z0-9._-]`; recommended convention is `BloodShaders-<pack.id>`. Return `false` without side effects if Iris is not installed.
- `reload()`: call `Iris.reload()`, return true when it completes. `shaderpacksDirectory(gameDir)` returns `gameDir.resolve("shaderpacks")`; prefer Iris's own `getShaderpacksDirectory()` inside `installAndActivate` when available and non-null.
- All Iris calls happen on the client thread. No background thread calls into Iris.

### 4.10 GLSL 410 Core standalone pass contract

Compiled `fullscreen.vert` and `fullscreen.frag` are `#version 410 core`. The vertex shader draws a fullscreen triangle from `gl_VertexID` with an empty VAO and exposes `out vec2 vUv`; the fragment shader declares `in vec2 vUv` and `out vec4 fragColor`. Built-in uniforms, all set by the pass every frame:

| Uniform | Type | Value |
|---|---|---|
| `uScene` | `sampler2D` | Copy of the scene color (texture unit 0) |
| `uResolution` | `vec2` | Render target width, height in pixels |
| `uTime` | `float` | Seconds since level load, wrapped by `uTime = (float)((seconds) % 3600.0)` |
| `uFrame` | `float` | Monotonic rendered-frame counter |
| `uMouse` | `vec2` | Cursor position normalized to `[0,1]`, origin top-left |
| `uIntensity` | `float` | Effective `intensity` uniform, default `1.0` |
| `u_<key>` | `float` | Every entry of `pack.effectiveUniforms(config, profile)` |

Built-in fallback shaders, used whenever no valid compiled shader exists or shader compilation fails:

```glsl
// fullscreen.vert
#version 410 core
out vec2 vUv;
void main() {
    vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
    vUv = pos * 0.5 + 0.5;
    gl_Position = vec4(pos, 0.0, 1.0);
}
```

```glsl
// fullscreen.frag
#version 410 core
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uScene;
uniform vec2 uResolution;
uniform float uTime;
uniform float uIntensity;
void main() {
    vec4 c = texture(uScene, vUv);
    vec2 p = vUv * 2.0 - 1.0;
    float vig = smoothstep(0.55, 1.25, length(p * vec2(1.0, 1.1)));
    float pulse = 0.85 + 0.15 * sin(uTime * 2.0);
    vec3 blood = vec3(0.42, 0.02, 0.03);
    c.rgb = mix(c.rgb, c.rgb * 0.55 + blood, vig * clamp(uIntensity, 0.0, 1.0) * pulse);
    fragColor = vec4(c.rgb, 1.0);
}
```

Fallback constants live in each loader's `StandalonePostPass` as `public static final String FALLBACK_VERT` and `FALLBACK_FRAG`, copied verbatim from the two blocks above.

### 4.11 `FrameBenchRecorder` and `BenchOptions`

```java
public final class FrameBenchRecorder {
    public FrameBenchRecorder(int warmupFrames, int measureFrames);
    public void frame(long nanoTimeNanos);   // first call starts the clock; next calls record deltas
    public boolean warmupDone();
    public boolean done();
    public int sampleCount();
    public Result result();                  // IllegalStateException when sampleCount() == 0
    public static Stats compute(double[] frameTimesMs);

    public record Stats(int sampleCount, double durationSeconds, double avgFps,
                        double p50Fps, double p95Fps, double p99Fps, double onePercentLowFps,
                        double avgFrameMs, double p50FrameMs, double p95FrameMs, double p99FrameMs,
                        double onePercentLowFrameMs, double minFrameMs, double maxFrameMs) {}

    public record Result(int warmupFrames, int requestedFrames, Stats stats, double[] frameTimesMs) {
        public String toJson(Map<String, Object> metadata, boolean includeSamples);
    }

    public static void writeJson(Path out, Result result, Map<String, Object> metadata,
                                 boolean includeSamples) throws IOException; // atomic write
}
```

Recording mechanics:

- Call `frame(now)` once per rendered frame, after the frame is presented. The first call sets the previous timestamp. Each later call computes `deltaMs = (now - previous) / 1_000_000.0` and updates `previous`. Non-positive deltas are ignored.
- The first `warmupFrames` valid deltas are discarded. The next `measureFrames` valid deltas are stored. `done()` becomes true when `measureFrames` samples exist. `warmupFrames=0` is valid. Memory is a preallocated `double[measureFrames]` (no boxing).
- With `n` samples sorted ascending as `s[0..n-1]`:
  - `avgFrameMs = sum(s) / n`; `durationSeconds = sum(s) / 1000.0`; `avgFps = n * 1000.0 / sum(s)`.
  - `idx(p) = max(0, ceil(p / 100.0 * n) - 1)` for `p` in `{50, 95, 99}`. `pXXFrameMs = s[idx(p)]`, `pXXFps = 1000.0 / pXXFrameMs`.
  - One-percent low: `k = max(1, ceil(0.01 * n))`; `onePercentLowFrameMs = mean(s[n-k .. n-1])` (mean of the `k` slowest frames); `onePercentLowFps = 1000.0 / onePercentLowFrameMs`.
  - `minFrameMs = s[0]`; `maxFrameMs = s[n-1]`.
- `Result.toJson` builds a `LinkedHashMap` starting with all metadata entries (skip null values), then writes the recorder keys: `warmupFrames`, `frames`, `durationSeconds`, `avgFps`, `p50Fps`, `p95Fps`, `p99Fps`, `onePercentLowFps`, `avgFrameMs`, `p50FrameMs`, `p95FrameMs`, `p99FrameMs`, `onePercentLowFrameMs`, `minFrameMs`, `maxFrameMs`. When `includeSamples` is true, append `"frameTimesMs":[...]` in capture order. Recorder keys override metadata keys with the same name. Use `BloodJson.stringify`. All numbers use `Locale.ROOT` semantics; Java `Double.toString` is acceptable.

`BenchOptions` parses the same system properties for every loader:

```java
public final class BenchOptions {
    public final boolean enabled;
    public final String pack;        // "" or "none" means keep current active pack
    public final String profile;     // default "default"
    public final String irisPack;    // "" or "none" disables Iris activation; "auto" -> BloodShaders-<packId>
    public final int frames;         // default 600, clamp [30, 100000]
    public final int warmup;         // default 120, clamp [0, 100000]
    public final int settleFrames;   // default 20, clamp [0, 1000]
    public final int timeoutSeconds; // default 300, clamp [30, 3600]
    public final Path out;           // absolute; default <gameDir>/bench-out/bloodshaders-<loader>-<pack>-<profile>.json
    public final Path screenshot;    // null when disabled; relative paths resolve against gameDir
    public final boolean quit;       // default true
    public final boolean autoWorld;  // default false
    public final boolean includeSamples; // default false
    public final String worldName;   // default "BloodShadersBench"

    public static BenchOptions fromSystemProperties(Path gameDir, String loader);
    public Map<String, Object> toMetadata();
}
```

Property keys:

| Property | Meaning |
|---|---|
| `bloodshaders.bench` | `true` enables the automated driver. Default `false`. |
| `bloodshaders.bench.pack` | Blood pack id to compile and activate. `none` or empty keeps the current active pack. |
| `bloodshaders.bench.profile` | Profile label included in JSON and passed to `BloodPackInfo.effectiveUniforms`. Default `default`. |
| `bloodshaders.bench.irisPack` | Non-empty/non-`none` activates Iris. `auto` expands to `BloodShaders-<packId>`. Any other value is the Iris shaderpack directory name to install/activate. |
| `bloodshaders.bench.frames` | Measured frame count. Default `600`. |
| `bloodshaders.bench.warmup` | Discarded warmup frames after settle. Default `120`. |
| `bloodshaders.bench.settleFrames` | Extra frames ignored after world/pack apply before warmup. Default `20`. |
| `bloodshaders.bench.out` | JSON output file. Relative paths resolve against `gameDir`. |
| `bloodshaders.bench.screenshot` | `true` writes `<out without .json>.png`; `false`/`none` disables; any other value is a path resolved against `gameDir`. Default disabled. |
| `bloodshaders.bench.quit` | `true` (default) closes Minecraft after writing. `false` leaves it running. |
| `bloodshaders.bench.autoWorld` | `true` creates and enters a singleplayer superflat world when no world is loaded. Default `false`. |
| `bloodshaders.bench.samples` | `true` includes raw `frameTimesMs`. Default `false`. |
| `bloodshaders.bench.timeoutSeconds` | Whole-driver watchdog. Default `300`. |
| `bloodshaders.bench.worldName` | World/save folder name for `autoWorld`. Default `BloodShadersBench`. |

Output JSON top-level keys: `schema` (`"bloodshaders.bench/1"`), `ok` (boolean), `error` (string, empty on success), `timestamp` (ISO-8601 UTC), `loader` (`neoforge`/`fabric`/`forge`), `mcVersion` (`1.21.1`), `modVersion`, `pack`, `profile`, `irisPack`, `irisActive`, `standaloneActive`, `backend`, `world`, `windowWidth`, `windowHeight`, `renderTargetWidth`, `renderTargetHeight`, `screenshotPath`, followed by all recorder keys. On failure, still write this object with `ok=false` and a non-empty `error`.

### 4.12 `ServerPackPayload`

```java
public record ServerPackPayload(int v, String packId, String name, String url,
                                String sha256, boolean required) {
    public static final int VERSION = 1;
    public String toJson();
    public static Optional<ServerPackPayload> parse(byte[] utf8Json);
}
```

`toJson()` emits `{"v":1,"packId":"...","name":"...","url":"https://...","sha256":"...","required":false}`. `parse` returns empty on malformed JSON, wrong `v`, blank `packId`, or a URL that is not `http://` or `https://` when non-empty. Payload UTF-8 bytes must stay below 32000 bytes.

## 5. NeoForge module (priority #1)

### 5.1 Entry point and runtime

`com.bloodshaders.neoforge.BloodShadersNeoForge`:

```java
@Mod("bloodshaders")
public final class BloodShadersNeoForge {
    public static final String MOD_ID = "bloodshaders";
    public BloodShadersNeoForge() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            NeoForgeBloodRuntime.init();
        }
    }
}
```

`NeoForgeBloodRuntime` is a lazily created client-only singleton initialized on the client thread:

- Paths: `gameDir = FMLPaths.GAMEDIR.get()`, `configDir = FMLPaths.CONFIGDIR.get()`, `shaderpacksDir = gameDir.resolve("shaderpacks")`. Build `BloodConfig`, `BloodPackRegistry`, `BloodCompilerBridge`, `BloodStats`, `BloodHotReloader`, `StandalonePostPass`, and `BenchDriver`. Call `registry.refresh()`, start the reloader when `config.hotReload` is true, set the stats backend, and if an active pack exists submit an asynchronous compile into `compiledDir/<id>`.
- All GL, screen, command, Iris, and reload-apply work runs on the Minecraft client thread. Use a single-thread daemon executor `bloodshaders-compile` for pack compilation; results are applied via `Minecraft.getInstance().execute(...)`.
- `applyCompileResult(BloodPackInfo pack, CompileResult result)`: records stats; calls `standalonePass.reload(compiledDir.resolve(pack.id), pack, config)`; then applies Iris according to `config.irisMode`: `DISABLED` never touches Iris; `AUTO` calls `IrisReflectionBridge.installAndActivate(pack, compiledDir, "BloodShaders-" + pack.id)` when Iris is installed and records the returned state; `REQUIRED` does the same and records an error when Iris is absent or activation fails. Iris is never required for standalone rendering.
- Standalone pass runs only when `config.enabled && config.standalonePass && active pack exists && pass ready && !IrisReflectionBridge.status().packInUse()`. `stats.setShaderMode` is `IRIS` when Iris reports `packInUse`, `STANDALONE` when the pass rendered this frame, else `OFF`.
- `usePack(String id)`: `registry.setActive(id)`; if true, find pack and submit compilation. `reloadPacks()`: `registry.refresh()` and submit compilation of the active pack. `toggleEnabled()`: flip `config.enabled`, save, update stats. `renderHud(...)`: draw only when `config.showHud && !mc.options.hideGui && mc.player != null`.
- `shutdown()` (on `ClientStoppingEvent`): close hot reloader, compiler, compile executor, and standalone GL resources.

### 5.2 Events and keybind

`com.bloodshaders.neoforge.client.NeoForgeModEvents` is annotated `@EventBusSubscriber(modid = "bloodshaders", bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)`:

- `@SubscribeEvent public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event)`: register `KeyMapping` objects:
  - `OPEN_SCREEN = new KeyMapping("key.bloodshaders.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.bloodshaders")` (keybind B).
  - `TOGGLE_SHADERS = new KeyMapping("key.bloodshaders.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.bloodshaders")`.
  - `RELOAD_PACK = new KeyMapping("key.bloodshaders.reload", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.bloodshaders")`.
- `@SubscribeEvent public static void onRegisterGuiLayers(RegisterGuiLayersEvent event)`: `event.registerAboveAll(ResourceLocation.fromNamespaceAndPath("bloodshaders", "hud"), (guiGraphics, deltaTracker) -> NeoForgeBloodRuntime.get().renderHud(guiGraphics, deltaTracker));`.

`com.bloodshaders.neoforge.client.NeoForgeGameEvents` is annotated `@EventBusSubscriber(modid = "bloodshaders", value = Dist.CLIENT)` (game bus):

- `onRegisterCommands(RegisterCommandsEvent event)`: `BloodShaderCommand.register(event.getDispatcher())`.
- `onClientTick(ClientTickEvent.Post event)`: call `NeoForgeBloodRuntime.get().tickClient()`. It consumes `OPEN_SCREEN` clicks to call `mc.setScreen(new BloodShaderScreen())`, `TOGGLE_SHADERS` to toggle, `RELOAD_PACK` to reload, drains hot-reload events, updates Iris/standalone stats, runs the bench driver, and handles pending world/apply work.
- `onRenderFrame(RenderFrameEvent.Post event)`: `runtime.onRenderFrame(System.nanoTime())` records a `BloodStats` frame and calls `benchDriver.onFrame(nanoTime)`.
- `onRenderLevelStage(RenderLevelStageEvent event)`: when `event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL`, call `runtime.onAfterLevel()` which renders `StandalonePostPass` if active (and is a no-op in Iris mode).
- `onClientStopping(ClientStoppingEvent event)`: call `runtime.shutdown()`.
- Optional server-pack receiver: register for custom payload `bloodshaders:pack` and call `ServerPackPayload.parse`; show a chat line with the recommended pack. Not required for first compile.

If `RenderFrameEvent.Post` is absent in the resolved 21.1.222 sources, subscribe to `ClientTickEvent.Post` for frame recording instead; keep the method name and semantics. Use the actual method names from the resolved NeoForge jar when the compiler reports a mismatch.

### 5.3 Command `/bloodshader`

`com.bloodshaders.neoforge.command.BloodShaderCommand`:

```java
public static void register(CommandDispatcher<CommandSourceStack> dispatcher);
```

Brigadier tree: literal `bloodshader` (requires `source.hasPermission(0)`):

- no args or `status`: report enabled, active pack (id + version or `none`), Iris status, shader mode, backend, average FPS, last compile error.
- `list`: list every pack id, name, version, and mark the active one.
- `use <pack>`: `StringArgumentType.word()` with suggestions from `registry.packs()`; unknown id returns `sendFailure`. Success calls `runtime.usePack(id)` and reports `Using <id> (compiling...)`.
- `reload`: calls `runtime.reloadPacks()` and reports reload started.
- `enable` / `disable`: set `config.enabled`, save, report state.
- `hud`: toggle `config.showHud`, save, report state.
- `iris <on|off|auto>`: set `config.irisMode`, save, report state.
- `bench`: print whether bench mode is enabled and the parsed options summary.

Use `Component.literal(...)` with gray/gray-white formatting; feedback uses `source.sendSuccess(() -> Component.literal(text), false)`. No command may throw out of Brigadier when compiler or Iris is missing.

### 5.4 `BloodShaderScreen`

`com.bloodshaders.neoforge.client.BloodShaderScreen extends Screen`:

- No-arg constructor calls `super(Component.translatable("screen.bloodshaders.title"))`. `isPauseScreen()` returns `false`.
- Widgets added in `init()`: a scrollable pack list (`ContainerObjectSelectionList<PackEntry>` sized `min(300, width - 40)` by `max(80, height - 120)`, centered), each entry renders `<name> (<id>) v<version>` and highlights the selected/active entry; clicking selects. Below it: `Apply` (`registry.setActive` + `runtime.usePack`, disabled when nothing selected), `Reload` (`runtime.reloadPacks()`), `On/Off` (toggle `config.enabled`), `HUD` (toggle `config.showHud`), `Iris` (cycles `AUTO -> DISABLED -> REQUIRED`), `Done` (close). Buttons use `Button.builder(...).bounds(...).build()`.
- An empty registry shows `Component.translatable("screen.bloodshaders.noPacks")` in the list area and disables Apply.
- A footer shows `mode=<shader mode> backend=<backend> packs=<n> lastError=<first 60 chars>`.
- `render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick)`: call `super.render`, draw centered title at y=12, footer at `height - 24`. Do not override mouse handling beyond what widgets need.
- Selection and button state are refreshed in `tick()` or after each button press.

Use the 1.21.1 widget constructors present in the resolved NeoForge sources; if `ContainerObjectSelectionList` differs, a vertical column of `Button` widgets with a simple scroll offset is an acceptable fallback that keeps the same class name and controls.

### 5.5 HUD overlay

`com.bloodshaders.neoforge.client.BloodHudOverlay`: static `void render(GuiGraphics guiGraphics, DeltaTracker deltaTracker)` called by the registered layer when HUD is enabled. Reads `runtime.stats().snapshot()` and draws four lines using `guiGraphics.drawString(Minecraft.getInstance().font, text, x, y, color, true)` with a translucent dark backing rectangle `guiGraphics.fill(x - 3, y - 3, x + maxWidth + 3, y + lineHeight * 4 + 1, 0x80000000)`:

```
BloodShaders [ON|OFF · IRIS|STANDALONE|OFF]
Pack: <activePack or none>
FPS <avgFps>  avg 1% low <onePercentLowFps>
Compiler <backend>  errs <compileErrors>  reloads <reloads>
```

Format floating values with `String.format(Locale.ROOT, "%.1f", value)`. Position by `config.hudCorner`: offset `hudOffsetX/Y` from the corresponding screen corner, accounting for text width and the 4-line height. Line colors: 0xFFFF5555 accent, 0xFFFFFFFF primary, 0xFFB0B0B0 secondary. No HUD when a screen is open, when the player is null, or when F1 hides the GUI.

### 5.6 `StandalonePostPass`

`com.bloodshaders.neoforge.client.StandalonePostPass implements AutoCloseable`:

```java
public void reload(Path compiledDir, BloodPackInfo pack, BloodConfig config); // schedule shader source + uniforms for next render
public boolean isReady();
public boolean renderedLastFrame();
public void render();          // called at RenderLevelStageEvent.Stage.AFTER_LEVEL on client thread
@Override public void close(); // delete GL objects on client thread
```

Exact render steps (all LWJGL calls come from the Minecraft-provided `org.lwjgl.opengl.*` classes):

1. Return immediately unless the runtime gate in section 5.1 is true, `Minecraft.getInstance().level != null`, the window is not iconic, the main render target exists and its width/height are > 0, and graphics mode is not `FABULOUS`.
2. On `reload`, stage `compiledDir/fullscreen.vert` and `fullscreen.frag` source strings and the effective uniform map. On the next `render`, compile/link a new program; on failure, log the info log, set `lastError` in stats, and compile the built-in fallback program instead. Never delete the current program until its replacement links.
3. Lazy-create shared GL objects once: an empty VAO, one sampler uniform lookup cache, one fullscreen temporary scene texture (`GL_TEXTURE_2D`, `GL_RGBA8` internal format, `GL_RGBA`, `GL_UNSIGNED_BYTE`, linear filtering, clamp to edge), and one FBO with that texture at attachment `GL_COLOR_ATTACHMENT0`. Reallocate the texture when render target width/height changes; delete and recreate FBO attachment on resize.
4. Capture current GL state needed for restore: draw/read framebuffer bindings, viewport, program, VAO, active texture unit, texture binding on unit 0, and enables for `GL_DEPTH_TEST`, `GL_BLEND`, `GL_CULL_FACE`, `GL_SCISSOR_TEST`, `GL_FRAMEBUFFER_SRGB`. Use `GL30.glGetInteger`/`GL11.glIsEnabled` and restore every saved value in a `finally` block.
5. Determine dimensions from `Minecraft.getInstance().getMainRenderTarget()`: `w = target.width`, `h = target.height` (fields on `RenderTarget`; fall back to `Minecraft.getInstance().getWindow().getWidth()/getHeight()`). Main draw FBO is the currently bound draw framebuffer; main read FBO is the currently bound read framebuffer. At `AFTER_LEVEL`, Minecraft's main target is bound; do not assume FBO id 0.
6. Bind `sceneFbo` as draw/read framebuffer, then `glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST)` from the main read FBO to `sceneFbo`. If the current read FBO equals `sceneFbo` or blit reports `GL_INVALID_OPERATION`, disable the pass for the frame and restore.
7. Bind the main draw FBO, set viewport `(0, 0, w, h)`, disable depth test, blend, cull face, and scissor test, set `GL_FRAMEBUFFER_SRGB` to the main target's state (leave disabled for the pass), use the program, bind `sceneTex` to unit 0, set uniforms: `uScene=0`, `uResolution=(w,h)`, `uTime`, `uFrame`, `uMouse`, `uIntensity` (default 1.0), and each `u_<key>` float from `pack.effectiveUniforms(config, profile)`. Bind the empty VAO and call `glDrawArrays(GL_TRIANGLES, 0, 3)`.
8. Increment `uFrame`, update `uTime` from `System.nanoTime()` relative to the first successful render, set `renderedLastFrame=true`, and restore state. `onAfterLevel()` reads and clears `renderedLastFrame()` to set the stats mode after rendering.
9. `close()` deletes program, VAO, texture, and FBO if their ids are non-zero and resets them to zero. Safe to call when nothing was created.

Never bind the main target's own color texture as `uScene`; always sample the blitted copy. Log shader compile/link errors once per changed source, not every frame.

### 5.7 Automated bench driver (`-Dbloodshaders.bench=true`)

Classes: `com.bloodshaders.neoforge.bench.BenchPhase` (enum `IDLE, AUTO_WORLD, APPLY, SETTLE, WARMUP, MEASURE, SCREENSHOT, WRITE, QUIT, DONE, FAILED`), `BenchDriver`, and `WorldAutoCreator`. `NeoForgeBloodRuntime.init()` creates `new BenchDriver(mc, BenchOptions.fromSystemProperties(gameDir, "neoforge"), runtime)`; when `options.enabled` is false the driver is inert.

`BenchDriver` public methods: `void tick()` (from `ClientTickEvent.Post`), `void onFrame(long nanoTime)` (from `RenderFrameEvent.Post`), `boolean enabled()`, `BenchPhase phase()`, `void abort(String reason)`. A timestamp `startedAtNanos` enforces `timeoutSeconds`.

Flow:

1. `IDLE -> AUTO_WORLD` on first tick. If a world and player are already loaded and no screen is open, skip to `APPLY`. Otherwise, when `options.autoWorld` is false just wait (watchdog fires on timeout). When true, wait until `mc.screen instanceof TitleScreen`, then call `WorldAutoCreator.create(mc, options.worldName)` once; if that throws, retry once after 40 ticks, then fail.
2. `WorldAutoCreator.create(Minecraft mc, String worldName)` creates and enters a singleplayer superflat creative world named `worldName` using the 1.21.1 `Minecraft.createWorldOpenFlows().createFreshLevel(...)` API (inspect the resolved 1.21.1 sources for the exact `LevelSettings`/`WorldOptions` constructor parameters; use default flat generator, creative mode, peaceful difficulty, allow commands, seed 0, no bonus chest). If the save already exists, load it with `WorldOpenFlows.loadLevel` instead of creating. After join, send `/gamemode creative`, `/time set noon`, `/weather clear`, `/gamerule doDaylightCycle false`, `/gamerule doWeatherCycle false` if the player has command permission (ignore failures silently). The world is ready when `mc.level != null && mc.player != null && mc.screen == null` and at least 20 game ticks passed since join.
3. `APPLY` (client thread, once, after world ready): resolve pack. If `options.pack` is non-empty and not `none`, find it in the registry; missing -> fail. If `none`/empty, use `registry.active()`; missing -> fail. Call `registry.setActive(pack.id)`, `runtime.setActiveProfile(options.profile)`, and compile synchronously: `CompileResult r = compiler.compile(pack, compiledDir.resolve(pack.id))`; `!r.ok()` -> fail with diagnostics. Call `standalonePass.reload(...)`. If `options.irisPack` is non-empty and not `none`: require `IrisReflectionBridge.isInstalled()`; target name is `"BloodShaders-" + pack.id` when value is `auto`, else the literal value; call `IrisReflectionBridge.installAndActivate(pack, compiledDir, target)`; false -> fail `"Iris activation failed"`. Record `irisActive = IrisReflectionBridge.status().packInUse()`; when Iris is active the standalone pass is not used. When `irisPack` is empty/`none`, ensure `config.enabled = true`, save, and verify standalone mode is active (otherwise fail `"No render backend active"`).
4. `SETTLE`: count `options.settleFrames` frame deltas in `onFrame` after `APPLY` completed; then reset the recorder baseline and enter `WARMUP`. Construct `FrameBenchRecorder(options.warmup, options.frames)` at `WARMUP` entry.
5. `WARMUP` then `MEASURE`: pass every `onFrame` delta to `recorder.frame(nanoTime)`; when `recorder.done()`, compute `Result` and move to `SCREENSHOT`.
6. `SCREENSHOT`: if `options.screenshot != null`, on the next tick request a vanilla screenshot into `gameDirectory/screenshots/bloodshaders-bench-<timestamp>.png` using `net.minecraft.client.Screenshot.grab(...)` (use the 1.21.1 overload present in resolved sources), copy to `options.screenshot`, creating parent directories; if capture fails, record a note in metadata but do not discard benchmark stats. Without a screenshot go straight to `WRITE`.
7. `WRITE`: build metadata per section 4.11 with `ok=true`, `error=""`, actual mode flags, backend, world name, window size (`mc.getWindow().getWidth()/getHeight()`), render target size, and backend; call `FrameBenchRecorder.writeJson(options.out, result, meta, options.includeSamples)`; log exactly `[BloodShaders] BENCH_RESULT <absoluteOutPath>`; enter `QUIT`.
8. `QUIT`: on the next client tick, if `options.quit`, call `mc.stop()` and start a daemon watchdog thread that calls `Runtime.getRuntime().halt(0)` after 30 seconds if the JVM has not exited. Enter `DONE`.
9. Any failure transitions to `FAILED`, logs `[BloodShaders] BENCH_ERROR <reason>`, writes an error JSON to `options.out` when possible, logs `[BloodShaders] BENCH_RESULT <out>` if written, and then follows the same `quit` behavior. Never throw from `tick` or `onFrame`.

Bench timing must observe real world rendering, not menus: only count frames after the world is ready, the apply step finished, and no screen (including loading/chat) is open. If `mc.screen != null` during SETTLE/WARMUP/MEASURE, ignore those frames and add them to a `skippedFrames` metadata field. Typing in chat or opening the pause menu therefore does not corrupt the samples.

## 6. Fabric module

Package `com.bloodshaders.fabric`. Uses Mojang mappings via Loom, so Minecraft class names match section 5.

- `BloodShadersFabricClient implements ClientModInitializer`: `onInitializeClient()` calls `FabricBloodRuntime.init()`, registers key bindings, event callbacks, command, HUD layer, world render hook, and optional bench driver.
- `FabricBloodRuntime`: same responsibilities and wiring as `NeoForgeBloodRuntime`, with paths from `FabricLoader.getInstance().getGameDir()` and `getConfigDir()` (`shaderpacksDir = gameDir.resolve("shaderpacks")`).
- `FabricKeybinds`: `KeyMapping OPEN_SCREEN` (B), `TOGGLE_SHADERS`, `RELOAD_PACK` registered with `KeyBindingHelper.registerKeyBinding(...)`; category `key.categories.bloodshaders`. Consume clicks in `ClientTickEvents.END_CLIENT_TICK`.
- `FabricEvents`: `ClientTickEvents.END_CLIENT_TICK` -> `runtime.tickClient()`; `ClientCommandRegistrationCallback.EVENT` -> `BloodShaderCommand.register(dispatcher)`; `HudRenderCallback.EVENT` -> `runtime.onHud(guiGraphics, deltaTracker)` (this callback is the per-frame hook: calls `stats.recordFrame(nanoTime)` and `benchDriver.onFrame(nanoTime)` when a world and player exist); `WorldRenderEvents.LAST` -> `runtime.onAfterLevel()` renders `StandalonePostPass`; `ClientLifecycleEvents.CLIENT_STOPPING` -> `runtime.shutdown()`.
- `command/BloodShaderCommand` uses Brigadier `CommandDispatcher<ClientCommandSource>` from `net.fabricmc.fabric.api.client.command.v2` with the same subcommands and behavior as section 5.3. Feedback uses `ClientCommandSource.sendFeedback(Component)` and `sendError(Component)`.
- `client/BloodShaderScreen`, `client/BloodHudOverlay`, `client/StandalonePostPass`: same behavior and public methods as sections 5.4-5.6, using `net.minecraft.client.Minecraft`, `KeyMapping`, `GuiGraphics`, `Button`, `DeltaTracker`, and `org.lwjgl.opengl.*`. Keep `FALLBACK_VERT`/`FALLBACK_FRAG` identical.
- `bench/FabricBenchDriver`: shares `BenchOptions`, `FrameBenchRecorder`, `BloodJson`, and the state machine in section 5.7. `autoWorld` uses the same `Minecraft.createWorldOpenFlows()` path as NeoForge. It is parity scope; if time-boxed, it may be a thin class that logs `BENCH_ERROR Fabric bench driver not implemented` and quits, but the class must exist and compile.
- Works on Quilt: no Fabric-only internal APIs, no mixin, no hard dependency on Fabric API modules beyond `fabric-command-api-v2`, `fabric-key-binding-api-v1`, `fabric-lifecycle-events-v1`, `fabric-rendering-v1` (all included in `fabric-api`).

## 7. Forge module

Package `com.bloodshaders.forge`. Mojang official mappings, MC 1.21.1, Forge 52.x.

- `BloodShadersForge` is `@Mod("bloodshaders")`. In its constructor call `DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> ForgeBloodRuntime::init)`. No loader work on dedicated server.
- `ForgeBloodRuntime`: same responsibilities and wiring as section 5.1, with `FMLPaths.GAMEDIR.get()`, `FMLPaths.CONFIGDIR.get()`, `gameDir.resolve("shaderpacks")`.
- `client/ForgeKeyMappings`: key constants `OPEN_SCREEN` (B), `TOGGLE_SHADERS`, `RELOAD_PACK`.
- `client/ForgeEvents`: `@Mod.EventBusSubscriber(modid = "bloodshaders", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)` for `RegisterKeyMappingsEvent` and `RegisterGuiLayersEvent`; `@Mod.EventBusSubscriber(modid = "bloodshaders", value = Dist.CLIENT)` for `RegisterCommandsEvent`, `TickEvent.ClientTickEvent` (run on `TickEvent.Phase.END`), `RenderLevelStageEvent` (`Stage.AFTER_LEVEL`), `RenderGuiEvent.Post` (HUD/frame recording; if unavailable use the registered GuiLayer callback once per frame, but avoid double counting), and `ClientStoppingEvent` if present (otherwise close on the first tick where `Minecraft.getInstance().level == null` after having joined and `mc.isRunning() == false`). Use `event.registerAboveAll(ResourceLocation.fromNamespaceAndPath("bloodshaders", "hud"), ...)` for the HUD layer.
- `command/BloodShaderCommand`: Brigadier `CommandDispatcher<CommandSourceStack>`, same tree and behavior as section 5.3.
- `client/BloodShaderScreen`, `client/BloodHudOverlay`, `client/StandalonePostPass`: same behavior as sections 5.4-5.6 with identical fallback shaders and uniforms.
- `bench/ForgeBenchDriver`: parity scope with `BenchOptions` and `FrameBenchRecorder`, wired through `ForgeEvents`; if time-boxed it may be a compiling stub that logs `BENCH_ERROR Forge bench driver not implemented` and follows `quit`.
- Verify all Forge event class names against the resolved `forge-1.21.1-52.0.3` sources before finalizing; do not guess signatures across ForgeGradle versions.

## 8. Paper plugin (server-side only)

Package `com.bloodshaders.paper`. **Paper is server-side only.** It cannot load shaders, run Blood or GLSL compilation, touch LWJGL, activate Iris, or render anything for a client. Its only client-facing function is advertising a recommended pack over plugin channel `bloodshaders:pack`; a client must install the NeoForge, Fabric, or Forge BloodShaders mod to act on it. Vanilla clients and clients without the mod ignore the channel. The plugin must not reference `BloodCompilerBridge`, `IrisReflectionBridge`, `StandalonePostPass`, or any `org.lwjgl.*` class.

- `BloodShadersPaperPlugin extends JavaPlugin`: `onEnable()` saves default config, loads `PaperConfig`, registers `BloodShaderCommand` as executor and tab completer for `bloodshader`, creates `ServerPackAdvertiser`, registers outgoing plugin channel `BloodShadersConstants.PACK_CHANNEL` on `getServer().getMessenger()`, registers the join listener, and logs a startup line stating server-side only and the recommended pack id (or `none`). `onDisable()` unregisters the outgoing channel and cancels advertiser tasks.
- `PaperConfig`: reads `recommended-pack.id`, `.name`, `.url`, `.sha256`, `advertise-on-join`, `advertise-delay-ticks` from `getConfig()`; validates id against `[a-z0-9][a-z0-9_-]{0,63}`, URL against `http://` or `https://`, and sha256 against 64 hex characters (empty allowed). `ServerPackPayload toPayload()` builds `new ServerPackPayload(1, id, name, url, sha256, false)`.
- `net/ServerPackAdvertiser implements Listener`: on `PlayerJoinEvent`, if `advertise-on-join` and `id` is non-empty, schedule a delayed task on the player's `EntityScheduler` (`player.getScheduler().runDelayed(plugin, task -> send(player), null, delayTicks)`) and check the player is still online. `send(Player player)`: `byte[] data = payload.toJson().getBytes(StandardCharsets.UTF_8)`; if `data.length >= 32000`, log and skip; call `player.sendPluginMessage(plugin, BloodShadersConstants.PACK_CHANNEL, data)`. `broadcast()`: send to every online player. Catch `Throwable` per send and log once.
- `command/BloodShaderCommand implements CommandExecutor, TabCompleter` with permission `bloodshaders.admin`:
  - `/bloodshader status`: show recommended id, name, URL, sha256 prefix, join advertisement state, and the server-side-only note.
  - `/bloodshader recommend <id> [url] [sha256]`: set id/url/sha256 in memory and `saveConfig()`, rebuild payload, broadcast; validate inputs and report errors in red.
  - `/bloodshader advertise [player]`: send to one online player (exact name match) or all online players; report count.
  - `/bloodshader reload`: `reloadConfig()`, reload `PaperConfig`, report values.
  - No args / unknown: show usage in chat.
- The client mod may optionally listen on `bloodshaders:pack` (section 4.12) and show a chat/toast message recommending the server pack; it must not auto-download or auto-enable packs without user confirmation.

## 9. Build and verification plan

Run from `/Users/hona/repos/blood-shaders/mod` with `../.toolchain/gradle/bin/gradle`.

| Step | Command | Pass condition |
|---|---|---|
| Common compiles | `:common:compileJava` | Zero errors, zero Minecraft imports |
| Paper builds | `:paper:build` | Jar contains `plugin.yml`, `com/bloodshaders/paper/*`, and `com/bloodshaders/core/*`; no LWJGL classes loaded |
| NeoForge compiles | `:neoforge:compileJava` | Zero errors against NeoForge 21.1.222 |
| Fabric compiles | `:fabric:compileJava` | Zero errors against MC 1.21.1 + Fabric API |
| Forge compiles | `:forge:compileJava` | Zero errors against Forge 1.21.1-52.0.3 |
| All jars | `:common:build :neoforge:build :fabric:build :forge:build :paper:build` | Artifacts in each `build/libs/` |
| NeoForge live smoke | `:neoforge:runClient` | Client reaches title screen, keybind B appears under BloodShaders category, screen opens |
| NeoForge automated bench | `:neoforge:runClient -Dbloodshaders.bench=true -Dbloodshaders.bench.pack=<id> -Dbloodshaders.bench.autoWorld=true -Dbloodshaders.bench.out=<abs.json> -Dbloodshaders.bench.screenshot=<abs.png>` | `<abs.json>` exists with `ok=true`, `frames` equal to requested count, all required metrics finite; screenshot exists; client exits |

Implementation order for a builder:

1. Root Gradle files and `common` (compile and unit-check JSON/recorder math if desired).
2. NeoForge module end-to-end, including screen, command, HUD, standalone pass, Iris bridge use, and bench driver. Run the live smoke and bench on the M4 MacBook Air.
3. Fabric module with parity for core features; bench driver parity or documented stub.
4. Forge module with parity for core features; bench driver parity or documented stub.
5. Paper plugin; verify `:paper:build` and that the plugin jar starts on Paper 1.21.1 with no client classes loading.

## 10. Acceptance checklist

- [ ] `mod/common` has zero compile-time MC/Iris/loader dependencies and embeds cleanly into every loader jar.
- [ ] `BloodCompilerBridge` uses LWJGL `Library.loadNative` + `JNI.invoke*` for `libblood_shader.dylib` and `ProcessBuilder` for `blood-shader`; both fall back cleanly to `UNAVAILABLE`.
- [ ] `BloodPackRegistry` discovers packs from config packs dir and shaderpacks dir, extracts zips safely, persists active pack, and survives malformed packs.
- [ ] `BloodHotReloader` uses WatchService, recursive registration, debounce, and client-thread event draining.
- [ ] `IrisReflectionBridge` has zero Iris compile dependency and all methods listed in section 4.9.
- [ ] `FrameBenchRecorder` reports avg, p50, p95, p99, and 1% low FPS with the exact formulas and atomic JSON writer.
- [ ] NeoForge supports keybind B, `/bloodshader`, `BloodShaderScreen`, HUD overlay, Iris activation, GLSL 410 Core standalone pass with fallback shaders, and every bench property in section 4.11.
- [ ] Fabric runs on Fabric and Quilt with the same feature set and entrypoint `com.bloodshaders.fabric.BloodShadersFabricClient`.
- [ ] Forge runs on Forge 1.21.1-52.x with the same feature set.
- [ ] Paper builds as a server-only plugin, registers `/bloodshader`, and advertises `bloodshaders:pack` without any client rendering claim or client-only class loading.
- [ ] All artifacts build with Gradle 8.10.2 and Java 21 on Apple Silicon.
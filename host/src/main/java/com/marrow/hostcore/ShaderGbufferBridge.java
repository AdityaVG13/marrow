package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.WrongMethodTypeException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone, version-agnostic OptiFine/Iris G-buffer and shadow pass bridge.
 *
 * <p>Provides:
 * <ul>
 *   <li>Canonical shadow and {@code gbuffers_*} stage IDs plus the OptiFine
 *       program fallback resolver and render-type/pipeline classifier for
 *       Minecraft 1.7.10, 1.21.1, and 26.1.2.</li>
 *   <li>{@link ShaderFrameUniforms}, a zero-allocation per-frame uniform
 *       container with {@code double}-precision 4x4 matrix inversion,
 *       interval-snapped orthographic shadow matrices, half-life smoothing,
 *       previous-frame double buffering, and deterministic little-endian
 *       serialization matching {@code packages/core/glsl/uniforms.blood} and
 *       {@code packages/engine/gpu/pass_graph_rt.blood}.</li>
 *   <li>A minimal {@link GlCallbacks} state machine managing frame, shadow,
 *       and stage transitions plus a single pre-translucent
 *       {@code depthtex0 -> depthtex1} snapshot per frame, with a strict
 *       single-{@code volatile} zero-call bypass when disabled.</li>
 * </ul>
 *
 * <p>Pure Java 8 with zero compile-time references to OpenGL bindings,
 * Minecraft classes, or third-party mod loaders.
 *
 * <h2>Verified Interceptor Hook Reference (Wave 13b Patch Plans)</h2>
 * <p>Descriptors below were verified with read-only {@code javap -p -s} against the
 * official client JARs and cross-checked against {@code packages/core/mappings/builtin.blood}.
 * Only Mojang/canonical names are listed here; runtime resolution always goes through
 * {@link SymbolTable}.
 *
 * <h3>Minecraft 1.21.1</h3>
 * <ul>
 *   <li>{@code com/mojang/blaze3d/platform/GlStateManager._glUseProgram (I)V}:
 *       public static, unobfuscated, mapped in {@code packages/core/mappings/builtin.blood:1511}
 *       (class at line 856). Confirmed via read-only {@code javap} to call
 *       {@code GL20.glUseProgram(I)V} directly with no program cache. Primary
 *       {@link #interceptUseProgram(int)} hook.</li>
 *   <li>{@code com/mojang/blaze3d/platform/GlStateManager._glBindFramebuffer (II)V}:
 *       public static, unobfuscated, mapped in {@code packages/core/mappings/builtin.blood:1512}.
 *       Confirmed via read-only {@code javap} to call {@code GL30.glBindFramebuffer(II)V}
 *       directly with no framebuffer cache, so no {@link ManagedGlStateSync} hook is needed on
 *       1.21.1. Primary {@link #interceptBindFramebuffer(int, int)} hook.</li>
 *   <li>{@code com/mojang/blaze3d/shaders/ProgramManager.glUseProgram (I)V}:
 *       public static, mapped in {@code packages/core/mappings/builtin.blood:1513} (class at
 *       line 857). Forwards straight to {@code GlStateManager._glUseProgram(I)V}.</li>
 *   <li>{@code com/mojang/blaze3d/pipeline/RenderTarget.bindWrite (Z)V}:
 *       public virtual, mapped in {@code builtin.blood} (with field {@code frameBufferId: I}
 *       and {@code unbindWrite ()V}). Dispatches to private {@code _bindWrite (Z)V}
 *       (mapped in {@code packages/core/mappings/builtin.blood:1514}), which calls
 *       {@code GlStateManager._glBindFramebuffer(0x8D40, frameBufferId)} and resets the viewport
 *       when the boolean argument is {@code true}. Use {@link #shouldSuppressBindWrite(int)} to
 *       avoid both FBO hijack and viewport reset.</li>
 *   <li>{@code net/minecraft/client/renderer/ShaderInstance.apply ()V}:
 *       public virtual, mapped in {@code builtin.blood} (with {@code clear ()V},
 *       {@code getId ()I}, {@code getName ()Ljava/lang/String;}). Caches the last program ID
 *       in a static field and calls {@code ProgramManager.glUseProgram(id)} only on change.</li>
 *   <li>{@code net/minecraft/client/renderer/RenderStateShard.setupRenderState ()V}:
 *       public virtual, mapped in {@code packages/core/mappings/builtin.blood:1515} (class at
 *       line 858; {@code clearRenderState ()V} at line 1516); inherited without override by
 *       {@code net/minecraft/client/renderer/RenderType} (class mapped in {@code builtin.blood}).
 *       Invoked at bytecode offset 4 of
 *       {@code LevelRenderer.renderSectionLayer (Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V}
 *       (private virtual, mapped in {@code builtin.blood}).</li>
 *   <li>{@code net/minecraft/client/renderer/LevelRenderer.renderClouds (Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V}:
 *       mapped in {@code builtin.blood}. Cloud suppression veto target.</li>
 * </ul>
 *
 * <h3>Minecraft 26.1.2 (unobfuscated)</h3>
 * <ul>
 *   <li>{@code com/mojang/blaze3d/opengl/GlStateManager._glUseProgram (I)V}:
 *       public static, mapped in {@code packages/core/mappings/builtin.blood:2444} (moved from
 *       {@code platform} to {@code opengl} package; class at line 1764). Delegates directly to
 *       {@code GL20.glUseProgram(I)V} after asserting the render thread.</li>
 *   <li>{@code com/mojang/blaze3d/opengl/GlStateManager._glBindFramebuffer (II)V}:
 *       public static, mapped in {@code packages/core/mappings/builtin.blood:2445}. Caches static
 *       {@code readFbo} and {@code writeFbo} fields and splits {@code 0x8D40} into separate
 *       {@code GL_READ_FRAMEBUFFER} ({@code 0x8CA8}) and {@code GL_DRAW_FRAMEBUFFER}
 *       ({@code 0x8CA9}) binds. Kept synchronized through {@link ManagedGlStateSync} under
 *       {@link #beginBypass()} so raw binds never leave the cache stale.</li>
 *   <li>{@code com/mojang/blaze3d/pipeline/RenderTarget}:
 *       mapped in {@code builtin.blood} ({@code width}, {@code height}, {@code resize (II)V},
 *       {@code getColorTexture}, {@code getDepthTexture}). Has no {@code bindWrite} method;
 *       render passes bind {@code GpuTextureView} targets through {@code GlCommandEncoder}.</li>
 *   <li>{@code com/mojang/blaze3d/opengl/GlCommandEncoder.createRenderPass} and
 *       {@code trySetup (Lcom/mojang/blaze3d/opengl/GlRenderPass;Ljava/util/Collection;)Z}:
 *       mapped in {@code builtin.blood}. {@code trySetup} caches {@code lastProgram: GlProgram}
 *       before calling {@code GlStateManager._glUseProgram(I)V}; {@code createRenderPass}
 *       calls {@code GlStateManager._glBindFramebuffer(II)V}.</li>
 *   <li>{@code com/mojang/blaze3d/opengl/GlProgram.getProgramId ()I}:
 *       mapped in {@code builtin.blood} (replaces {@code ShaderInstance}).</li>
 *   <li>{@code net/minecraft/client/renderer/rendertype/RenderType}:
 *       unmapped in {@code builtin.blood} (moved into {@code rendertype} package; holds
 *       {@code RenderSetup} and {@code RenderPipeline}, no {@code setupRenderState} method).</li>
 *   <li>{@code net/minecraft/client/renderer/CloudRenderer.render (ILnet/minecraft/client/CloudStatus;FILnet/minecraft/world/phys/Vec3;JF)V}:
 *       mapped in {@code builtin.blood}. Cloud suppression veto target.</li>
 * </ul>
 *
 * <h3>Minecraft 1.7.10</h3>
 * <ul>
 *   <li>{@code net/minecraft/client/shader/Framebuffer.bindFramebuffer (Z)V}:
 *       public virtual, mapped in {@code builtin.blood} (with field {@code framebufferObject: I}
 *       and {@code unbindFramebuffer ()V}). Calls {@code OpenGlHelper.glBindFramebuffer} and
 *       optionally resets the viewport.</li>
 *   <li>{@code net/minecraft/client/renderer/OpenGlHelper.glUseProgram (I)V}:
 *       public static, unmapped in {@code builtin.blood}. Dispatches to
 *       {@code ARBShaderObjects.glUseProgramObjectARB} or {@code GL20.glUseProgram}.</li>
 *   <li>{@code net/minecraft/client/renderer/OpenGlHelper.glBindFramebuffer (II)V}:
 *       public static, unmapped in {@code builtin.blood}. Dispatches to {@code GL30},
 *       {@code ARBFramebufferObject}, or {@code EXTFramebufferObject}.</li>
 *   <li>{@code GlStateManager}, {@code ShaderInstance}, and {@code RenderType} do not exist
 *       in 1.7.10 (fixed-function OpenGL plus {@code OpenGlHelper}).</li>
 *   <li>{@code net/minecraft/client/renderer/RenderGlobal.renderClouds (F)V}:
 *       mapped in {@code builtin.blood}. Cloud suppression veto target.</li>
 * </ul>
 */
public final class ShaderGbufferBridge {

    // -----------------------------------------------------------------------
    // Canonical stage IDs
    // -----------------------------------------------------------------------

    /** No active shader stage / fallback root sentinel. */
    public static final int STAGE_NONE = 0;
    /** Root shadow pass ({@code shadow}). */
    public static final int STAGE_SHADOW = 1;
    /** Opaque solid geometry in the shadow pass ({@code shadow_solid}). */
    public static final int STAGE_SHADOW_SOLID = 2;
    /** Alpha-tested cutout geometry in the shadow pass ({@code shadow_cutout}). */
    public static final int STAGE_SHADOW_CUTOUT = 3;
    /** Translucent geometry in the shadow pass ({@code shadow_water}). */
    public static final int STAGE_SHADOW_WATER = 4;
    /** Entity geometry in the shadow pass ({@code shadow_entities}). */
    public static final int STAGE_SHADOW_ENTITIES = 5;

    /** Root untextured geometry pass ({@code gbuffers_basic}). */
    public static final int STAGE_GBUFFERS_BASIC = 10;
    /** Untextured sky pass ({@code gbuffers_skybasic}). */
    public static final int STAGE_GBUFFERS_SKYBASIC = 11;
    /** Textured sky/celestial pass ({@code gbuffers_skytextured}). */
    public static final int STAGE_GBUFFERS_SKYTEXTURED = 12;
    /** Clouds pass ({@code gbuffers_clouds}). */
    public static final int STAGE_GBUFFERS_CLOUDS = 13;
    /** Solid and cutout terrain pass ({@code gbuffers_terrain}). */
    public static final int STAGE_GBUFFERS_TERRAIN = 14;
    /** Block breaking overlay pass ({@code gbuffers_damagedblock}). */
    public static final int STAGE_GBUFFERS_DAMAGEDBLOCK = 15;
    /** Block entity pass ({@code gbuffers_block}). */
    public static final int STAGE_GBUFFERS_BLOCK = 16;
    /** Beacon beam pass ({@code gbuffers_beaconbeam}). */
    public static final int STAGE_GBUFFERS_BEACONBEAM = 17;
    /** Item pass ({@code gbuffers_item}). */
    public static final int STAGE_GBUFFERS_ITEM = 18;
    /** Entity pass ({@code gbuffers_entities}). */
    public static final int STAGE_GBUFFERS_ENTITIES = 19;
    /** Enchantment glint pass ({@code gbuffers_armor_glint}). */
    public static final int STAGE_GBUFFERS_ARMOR_GLINT = 20;
    /** Rain and snow pass ({@code gbuffers_weather}). */
    public static final int STAGE_GBUFFERS_WEATHER = 21;
    /** Opaque first-person hand pass ({@code gbuffers_hand}). */
    public static final int STAGE_GBUFFERS_HAND = 22;
    /** Translucent water and glass pass ({@code gbuffers_water}). */
    public static final int STAGE_GBUFFERS_WATER = 23;
    /** Translucent first-person hand pass ({@code gbuffers_hand_water}). */
    public static final int STAGE_GBUFFERS_HAND_WATER = 24;
    /** Textured unlit geometry pass ({@code gbuffers_textured}). */
    public static final int STAGE_GBUFFERS_TEXTURED = 25;
    /** Textured lit geometry pass ({@code gbuffers_textured_lit}). */
    public static final int STAGE_GBUFFERS_TEXTURED_LIT = 26;

    /** Highest canonical stage ID defined by this bridge. */
    public static final int MAX_STAGE_ID = STAGE_GBUFFERS_TEXTURED_LIT;
    /** Dense table length required to index all {@code STAGE_*} constants directly. */
    public static final int STAGE_TABLE_SIZE = MAX_STAGE_ID + 1;

    // -----------------------------------------------------------------------
    // Canonical Iris/OptiFine renderStage ordinals (matches glsl/compat.blood 1:1)
    // -----------------------------------------------------------------------

    /** No active render stage ({@code MC_RENDER_STAGE_NONE}). */
    public static final int MC_RENDER_STAGE_NONE = 0;
    /** Untextured sky dome ({@code MC_RENDER_STAGE_SKY}). */
    public static final int MC_RENDER_STAGE_SKY = 1;
    /** Sunrise and sunset horizon band ({@code MC_RENDER_STAGE_SUNSET}). */
    public static final int MC_RENDER_STAGE_SUNSET = 2;
    /** Custom textured skybox ({@code MC_RENDER_STAGE_CUSTOM_SKY}). */
    public static final int MC_RENDER_STAGE_CUSTOM_SKY = 3;
    /** Sun quad ({@code MC_RENDER_STAGE_SUN}). */
    public static final int MC_RENDER_STAGE_SUN = 4;
    /** Moon quad ({@code MC_RENDER_STAGE_MOON}). */
    public static final int MC_RENDER_STAGE_MOON = 5;
    /** Stars geometry ({@code MC_RENDER_STAGE_STARS}). */
    public static final int MC_RENDER_STAGE_STARS = 6;
    /** Dark lower-hemisphere sky / void disc ({@code MC_RENDER_STAGE_VOID}). */
    public static final int MC_RENDER_STAGE_VOID = 7;
    /** Opaque solid terrain ({@code MC_RENDER_STAGE_TERRAIN_SOLID}). */
    public static final int MC_RENDER_STAGE_TERRAIN_SOLID = 8;
    /** Mipped cutout terrain ({@code MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED}). */
    public static final int MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED = 9;
    /** Non-mipped cutout terrain ({@code MC_RENDER_STAGE_TERRAIN_CUTOUT}). */
    public static final int MC_RENDER_STAGE_TERRAIN_CUTOUT = 10;
    /** Entities ({@code MC_RENDER_STAGE_ENTITIES}). */
    public static final int MC_RENDER_STAGE_ENTITIES = 11;
    /** Block entities ({@code MC_RENDER_STAGE_BLOCK_ENTITIES}). */
    public static final int MC_RENDER_STAGE_BLOCK_ENTITIES = 12;
    /** Block breaking overlay ({@code MC_RENDER_STAGE_DESTROY}). */
    public static final int MC_RENDER_STAGE_DESTROY = 13;
    /** Block selection outline ({@code MC_RENDER_STAGE_OUTLINE}). */
    public static final int MC_RENDER_STAGE_OUTLINE = 14;
    /** Debug renderers ({@code MC_RENDER_STAGE_DEBUG}). */
    public static final int MC_RENDER_STAGE_DEBUG = 15;
    /** Opaque first-person hand ({@code MC_RENDER_STAGE_HAND_SOLID}). */
    public static final int MC_RENDER_STAGE_HAND_SOLID = 16;
    /** Translucent terrain and water ({@code MC_RENDER_STAGE_TERRAIN_TRANSLUCENT}). */
    public static final int MC_RENDER_STAGE_TERRAIN_TRANSLUCENT = 17;
    /** Tripwire terrain layer ({@code MC_RENDER_STAGE_TRIPWIRE}). */
    public static final int MC_RENDER_STAGE_TRIPWIRE = 18;
    /** Particles ({@code MC_RENDER_STAGE_PARTICLES}). */
    public static final int MC_RENDER_STAGE_PARTICLES = 19;
    /** Clouds ({@code MC_RENDER_STAGE_CLOUDS}). */
    public static final int MC_RENDER_STAGE_CLOUDS = 20;
    /** Rain and snow precipitation ({@code MC_RENDER_STAGE_RAIN_SNOW}). */
    public static final int MC_RENDER_STAGE_RAIN_SNOW = 21;
    /** World border ({@code MC_RENDER_STAGE_WORLD_BORDER}). */
    public static final int MC_RENDER_STAGE_WORLD_BORDER = 22;
    /** Translucent first-person hand ({@code MC_RENDER_STAGE_HAND_TRANSLUCENT}). */
    public static final int MC_RENDER_STAGE_HAND_TRANSLUCENT = 23;
    /** Highest canonical {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23}). */
    public static final int MAX_MC_RENDER_STAGE = MC_RENDER_STAGE_HAND_TRANSLUCENT;

    // -----------------------------------------------------------------------
    // Canonical vertex attribute locations (matches glsl/compat.blood 1:1)
    // -----------------------------------------------------------------------

    /** Vertex attribute location for position ({@code aPosition}, {@code gl_Vertex}, {@code vaPosition}). */
    public static final int ATTR_LOC_POSITION = 0;
    /** Vertex attribute location for vertex color ({@code aColor}, {@code gl_Color}, {@code vaColor}). */
    public static final int ATTR_LOC_COLOR = 1;
    /** Vertex attribute location for primary UV ({@code aUv}, {@code gl_MultiTexCoord0}, {@code vaUV0}). */
    public static final int ATTR_LOC_UV0 = 2;
    /** Vertex attribute location for lightmap UV ({@code aLightmap}, {@code gl_MultiTexCoord1}, {@code gl_MultiTexCoord2}, {@code vaUV2}). */
    public static final int ATTR_LOC_LIGHTMAP = 3;
    /** Vertex attribute location for vertex normal ({@code aNormal}, {@code gl_Normal}, {@code vaNormal}). */
    public static final int ATTR_LOC_NORMAL = 4;
    /** Vertex attribute location for OptiFine/Iris block or entity ID ({@code mc_Entity}). */
    public static final int ATTR_LOC_MC_ENTITY = 5;
    /** Vertex attribute location for OptiFine/Iris sprite midpoint UV ({@code mc_midTexCoord}). */
    public static final int ATTR_LOC_MC_MID_TEX_COORD = 6;
    /** Vertex attribute location for OptiFine/Iris surface tangent ({@code at_tangent}). */
    public static final int ATTR_LOC_AT_TANGENT = 7;
    /** Vertex attribute location for Iris block-center offset ({@code at_midBlock}). */
    public static final int ATTR_LOC_AT_MID_BLOCK = 8;
    /** Vertex attribute location for entity overlay UV ({@code aOverlay}, {@code vaUV1}). */
    public static final int ATTR_LOC_UV1 = 9;
    /** Vertex attribute location for legacy fog coordinate ({@code aFogCoord}, {@code gl_FogCoord}). */
    public static final int ATTR_LOC_FOG_COORD = 10;
    /** Total number of canonical vertex attribute slots ({@code 0..10}). */
    public static final int ATTR_LOC_COUNT = 11;

    /** Number of {@code mat4} entries in {@code marrow_TextureMatrix[8]}. */
    public static final int TEXTURE_MATRIX_COUNT = 8;
    /** Total float count of {@code marrow_TextureMatrix[8]} ({@code 8 * 16 = 128}). */
    public static final int TEXTURE_MATRIX_FLOATS = TEXTURE_MATRIX_COUNT * 16;
    /** Default {@code alphaTestRef} cutoff for non-mipped cutout terrain and entities. */
    public static final float DEFAULT_ALPHA_TEST_REF_CUTOUT = 0.1f;
    /** Default {@code alphaTestRef} cutoff for mipped cutout terrain layers. */
    public static final float DEFAULT_ALPHA_TEST_REF_CUTOUT_MIPPED = 0.5f;
    /** Dedicated texture unit bound to the neutral 1x1 {@code normals} fallback texture (vanilla uses 0..2). */
    public static final int DEFAULT_NORMAL_TEX_UNIT = 3;
    /** Dedicated texture unit bound to the neutral 1x1 {@code specular} fallback texture (top of 26..31). */
    public static final int DEFAULT_SPECULAR_TEX_UNIT = 31;

    // -----------------------------------------------------------------------
    // OpenGL constants (used across GlCallbacks and reflective bindings)
    // -----------------------------------------------------------------------

    /** {@code GL_NONE}. */
    public static final int GL_NONE = 0x0000;
    /** {@code GL_TRIANGLES}. */
    public static final int GL_TRIANGLES = 0x0004;
    /** {@code GL_DEPTH_BUFFER_BIT}. */
    public static final int GL_DEPTH_BUFFER_BIT = 0x0100;
    /** {@code GL_CULL_FACE}. */
    public static final int GL_CULL_FACE = 0x0B44;
    /** {@code GL_DEPTH_TEST}. */
    public static final int GL_DEPTH_TEST = 0x0B71;
    /** {@code GL_VIEWPORT}. */
    public static final int GL_VIEWPORT = 0x0BA2;
    /** {@code GL_BLEND}. */
    public static final int GL_BLEND = 0x0BE2;
    /** {@code GL_UNPACK_ROW_LENGTH}. */
    public static final int GL_UNPACK_ROW_LENGTH = 0x0CF2;
    /** {@code GL_UNPACK_SKIP_ROWS}. */
    public static final int GL_UNPACK_SKIP_ROWS = 0x0CF3;
    /** {@code GL_UNPACK_SKIP_PIXELS}. */
    public static final int GL_UNPACK_SKIP_PIXELS = 0x0CF4;
    /** {@code GL_UNPACK_ALIGNMENT}. */
    public static final int GL_UNPACK_ALIGNMENT = 0x0CF5;
    /** {@code GL_TEXTURE_2D}. */
    public static final int GL_TEXTURE_2D = 0x0DE1;
    /** {@code GL_TEXTURE_WIDTH}. */
    public static final int GL_TEXTURE_WIDTH = 0x1000;
    /** {@code GL_TEXTURE_HEIGHT}. */
    public static final int GL_TEXTURE_HEIGHT = 0x1001;
    /** {@code GL_UNSIGNED_BYTE}. */
    public static final int GL_UNSIGNED_BYTE = 0x1401;
    /** {@code GL_FLOAT}. */
    public static final int GL_FLOAT = 0x1406;
    /** {@code GL_RGBA}. */
    public static final int GL_RGBA = 0x1908;
    /** {@code GL_NEAREST}. */
    public static final int GL_NEAREST = 0x2600;
    /** {@code GL_TEXTURE_MAG_FILTER}. */
    public static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    /** {@code GL_TEXTURE_MIN_FILTER}. */
    public static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    /** {@code GL_TEXTURE_WRAP_S}. */
    public static final int GL_TEXTURE_WRAP_S = 0x2802;
    /** {@code GL_TEXTURE_WRAP_T}. */
    public static final int GL_TEXTURE_WRAP_T = 0x2803;
    /** {@code GL_RGBA8}. */
    public static final int GL_RGBA8 = 0x8058;
    /** {@code GL_TEXTURE_BINDING_2D}. */
    public static final int GL_TEXTURE_BINDING_2D = 0x8069;
    /** {@code GL_CLAMP_TO_EDGE}. */
    public static final int GL_CLAMP_TO_EDGE = 0x812F;
    /** {@code GL_TEXTURE_MAX_LEVEL}. */
    public static final int GL_TEXTURE_MAX_LEVEL = 0x813D;
    /** {@code GL_TEXTURE0}. */
    public static final int GL_TEXTURE0 = 0x84C0;
    /** {@code GL_ACTIVE_TEXTURE}. */
    public static final int GL_ACTIVE_TEXTURE = 0x84E0;
    /** {@code GL_VERTEX_ARRAY_BINDING}. */
    public static final int GL_VERTEX_ARRAY_BINDING = 0x85B5;
    /** {@code GL_ARRAY_BUFFER}. */
    public static final int GL_ARRAY_BUFFER = 0x8892;
    /** {@code GL_ARRAY_BUFFER_BINDING}. */
    public static final int GL_ARRAY_BUFFER_BINDING = 0x8894;
    /** {@code GL_STATIC_DRAW}. */
    public static final int GL_STATIC_DRAW = 0x88E4;
    /** {@code GL_PIXEL_UNPACK_BUFFER}. */
    public static final int GL_PIXEL_UNPACK_BUFFER = 0x88EC;
    /** {@code GL_PIXEL_UNPACK_BUFFER_BINDING}. */
    public static final int GL_PIXEL_UNPACK_BUFFER_BINDING = 0x88EF;
    /** {@code GL_CURRENT_PROGRAM}. */
    public static final int GL_CURRENT_PROGRAM = 0x8B8D;
    /** {@code GL_DRAW_FRAMEBUFFER_BINDING} / {@code GL_FRAMEBUFFER_BINDING}. */
    public static final int GL_FRAMEBUFFER_BINDING = 0x8CA6;
    /** {@code GL_DRAW_FRAMEBUFFER_BINDING} (alias of {@link #GL_FRAMEBUFFER_BINDING}). */
    public static final int GL_DRAW_FRAMEBUFFER_BINDING = GL_FRAMEBUFFER_BINDING;
    /** {@code GL_READ_FRAMEBUFFER}. */
    public static final int GL_READ_FRAMEBUFFER = 0x8CA8;
    /** {@code GL_DRAW_FRAMEBUFFER}. */
    public static final int GL_DRAW_FRAMEBUFFER = 0x8CA9;
    /** {@code GL_READ_FRAMEBUFFER_BINDING}. */
    public static final int GL_READ_FRAMEBUFFER_BINDING = 0x8CAA;
    /** {@code GL_COLOR_ATTACHMENT0}. */
    public static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    /** {@code GL_DEPTH_ATTACHMENT}. */
    public static final int GL_DEPTH_ATTACHMENT = 0x8D00;
    /** {@code GL_FRAMEBUFFER}. */
    public static final int GL_FRAMEBUFFER = 0x8D40;
    /** {@code GL_COLOR_BUFFER_BIT}. */
    public static final int GL_COLOR_BUFFER_BIT = 0x4000;
    /** {@code GL_DEPTH_WRITEMASK}. */
    public static final int GL_DEPTH_WRITEMASK = 0x0B72;
    /** {@code GL_DEPTH_CLEAR_VALUE}. */
    public static final int GL_DEPTH_CLEAR_VALUE = 0x0B73;
    /** {@code GL_SCISSOR_TEST}. */
    public static final int GL_SCISSOR_TEST = 0x0C11;
    /** {@code GL_COLOR_CLEAR_VALUE}. */
    public static final int GL_COLOR_CLEAR_VALUE = 0x0C22;
    /** {@code GL_COLOR_WRITEMASK}. */
    public static final int GL_COLOR_WRITEMASK = 0x0C23;
    /** {@code GL_MAX_DRAW_BUFFERS}. */
    public static final int GL_MAX_DRAW_BUFFERS = 0x8824;
    /** {@code GL_DRAW_BUFFER0}. */
    public static final int GL_DRAW_BUFFER0 = 0x8825;
    /** {@code GL_RASTERIZER_DISCARD}. */
    public static final int GL_RASTERIZER_DISCARD = 0x8C89;
    /** {@code GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE}. */
    public static final int GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE = 0x8CD0;

    // -----------------------------------------------------------------------
    // Shadow, smoothing, and viewport defaults
    // -----------------------------------------------------------------------

    /** Standard low/default shadow map dimension in texels. */
    public static final int SHADOW_RES_1024 = 1024;
    /** Standard medium shadow map dimension in texels. */
    public static final int SHADOW_RES_2048 = 2048;
    /** Standard high shadow map dimension in texels. */
    public static final int SHADOW_RES_4096 = 4096;
    /** Default shadow map dimension ({@code shadowMapResolution = 1024}). */
    public static final int DEFAULT_SHADOW_RESOLUTION = SHADOW_RES_1024;
    /** Maximum accepted shadow map dimension in texels. */
    public static final int MAX_SHADOW_RESOLUTION = 16384;
    /** Default shadow frustum half-extent in blocks ({@code shadowDistance = 160.0}). */
    public static final float DEFAULT_SHADOW_DISTANCE = 160.0f;
    /** Default shadow grid snap interval in blocks ({@code shadowIntervalSize = 2.0}). */
    public static final float DEFAULT_SHADOW_INTERVAL_SIZE = 2.0f;
    /** Default wetness ramp-up half-life in seconds ({@code wetnessHalflife = 600.0}). */
    public static final float DEFAULT_WETNESS_HALF_LIFE = 600.0f;
    /** Default wetness dry-out half-life in seconds ({@code drynessHalflife = 200.0}). */
    public static final float DEFAULT_DRYNESS_HALF_LIFE = 200.0f;
    /** Default eye brightness smoothing half-life in seconds ({@code eyeBrightnessHalflife = 10.0}). */
    public static final float DEFAULT_EYE_BRIGHTNESS_HALF_LIFE = 10.0f;
    /** Default viewport width in pixels before the host reports one. */
    public static final int DEFAULT_VIEW_WIDTH = 1280;
    /** Default viewport height in pixels before the host reports one. */
    public static final int DEFAULT_VIEW_HEIGHT = 720;
    /** Maximum number of MRT draw buffers accepted in a single {@code drawBuffers} call. */
    public static final int MAX_DRAW_BUFFERS = 16;
    /** Maximum failed {@code depthtex1} depth-blit attempts permitted in a single frame. */
    public static final int MAX_DEPTH_BLIT_FAILURES_PER_FRAME = 2;

    private static final double LN2 = Math.log(2.0);
    private static final float FRAME_TIME_COUNTER_WRAP = 3600.0f;
    private static final int MAX_EYE_LIGHT = 240;
    private static final int UNIFORM_CACHE_SLOTS = 64;
    private static final int UNIFORM_CACHE_MASK = UNIFORM_CACHE_SLOTS - 1;

    private static final ThreadLocal<double[]> STATIC_INVERT_SCRATCH = new ThreadLocal<double[]>() {
        @Override
        protected double[] initialValue() {
            return new double[32];
        }
    };

    // -----------------------------------------------------------------------
    // Instance state
    // -----------------------------------------------------------------------

    private final Object lifecycleLock = new Object();
    private volatile boolean enabled;
    private volatile boolean interceptActive;
    private volatile boolean pendingDisableRestore;
    private volatile Thread frameThread;
    private boolean enteringScope;

    private final GlCallbacks gl;
    private final ShaderFrameUniforms uniforms;
    private final HostDiagRing diag;
    private volatile ManagedGlStateSync managedGlStateSync;

    private final int[] stagePrograms = new int[STAGE_TABLE_SIZE];
    private boolean stageProgramsFullyResolved;
    private final int[] stageFbos = new int[STAGE_TABLE_SIZE];
    private final int[][] stageDrawBuffers = new int[STAGE_TABLE_SIZE][];
    private final float[] stageAlphaTestRef = new float[STAGE_TABLE_SIZE];
    private int[] defaultDrawBuffers;

    private final float[] textureMatrices = new float[TEXTURE_MATRIX_FLOATS];
    private final float[] chunkOffset = new float[3];
    private int entityId = -1;
    private volatile int packWaterEntityId;
    private boolean waterEntityAttribActive;
    private int renderStageOverride = -1;
    private int layerRenderStage = -1;

    private static final int MAX_GBUFFER_COLOR_ATTACHMENTS = 8;
    private static final int DIRTY_CHUNK = 1 << 0;
    private static final int DIRTY_MV = 1 << 1;
    private static final int DIRTY_PROJ = 1 << 2;
    private static final int DIRTY_TEXMAT = 1 << 3;
    private static final int DIRTY_SAMPLERS = 1 << 4;
    private static final int DIRTY_STAGE_SCALARS = 1 << 5;
    private static final int DIRTY_COLOR_MOD = 1 << 6;
    private static final int DIRTY_RENDER_STAGE = 1 << 7;
    private static final int DIRTY_ALL = 0xFF;

    private static volatile String renderTargetFboFieldName;
    private static volatile Class<?> renderTargetFboClass;
    private static volatile MethodHandle renderTargetFboGetter;

    private final int[] cachedProgId = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocTexMatrix = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocChunkOffset = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocAlphaTestRef = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocEntityColor = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocEntityId = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocRenderStage = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLastRenderStage = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocNormals = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocSpecular = new int[UNIFORM_CACHE_SLOTS];
    private final int[] cachedLocAtlasSize = new int[UNIFORM_CACHE_SLOTS];

    private static final int TEX_DIM_CACHE_SLOTS = 64;
    private static final int TEX_DIM_CACHE_MASK = TEX_DIM_CACHE_SLOTS - 1;
    private static final int ATLAS_MIN_WIDTH = 256;
    private final int[] cachedTexDimId = new int[TEX_DIM_CACHE_SLOTS];
    private final int[] cachedTexDimW = new int[TEX_DIM_CACHE_SLOTS];
    private final int[] cachedTexDimH = new int[TEX_DIM_CACHE_SLOTS];
    private final AtomicBoolean pendingTextureDimInvalidation = new AtomicBoolean();
    private int lastUploadedAtlasProg;
    private int lastUploadedAtlasW;
    private int lastUploadedAtlasH;

    private static final int SKY_VOID_SEGMENTS = 8;
    // 8 skirt quads (2 triangles each) plus 8 bottom cap triangles = 24 triangles = 72 vertices.
    private static final int SKY_VOID_VERTEX_COUNT = SKY_VOID_SEGMENTS * 9;
    private static final int SKY_VOID_FLOATS_PER_VERTEX = 7;
    private static final float SKY_VOID_RADIUS = 64.0f;
    // Matches vanilla sky disc slope (16 / 512 = 0.03125) with slight upward overlap to avoid seams.
    private static final float SKY_VOID_TOP_Y = 2.02f;
    private static final float SKY_VOID_BOTTOM_Y = -2.0f;

    private final int[] cachedDrawProgId = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowChunkOffset = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocChunkOffsetCap = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowMv = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocModelViewMat = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowModelView = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocModelViewMatrix = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowProj = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocProjMat = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowProjShort = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocProjMatrix = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowMvp = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMvpMatrix = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowMvInv = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowProjInv = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowMvpInv = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowNormalMat = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowNormalMatSnake = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocNormalMatrix = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowTexMat0 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowTexMat1 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocColorModulator = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocGtexture = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocMarrowTexture = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocTexture = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocTex = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocSampler0 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocLightmap = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocSampler2 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocOverlay = new int[UNIFORM_CACHE_SLOTS];
    private final int[] dLocSampler1 = new int[UNIFORM_CACHE_SLOTS];

    private final int[] cachedVanillaProgId = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocChunkOffset = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocModelView = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocProj = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocTexMat = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocSampler0 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocSampler1 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocSampler2 = new int[UNIFORM_CACHE_SLOTS];
    private final int[] vLocColorModulator = new int[UNIFORM_CACHE_SLOTS];

    private final float[] capturedChunkOffset = new float[3];
    private final float[] capturedMv = new float[16];
    private final float[] capturedProj = new float[16];
    private final float[] capturedTexMat = new float[16];
    private final float[] capturedColorMod = new float[4];
    private final float[] scratchMvp = new float[16];
    private final float[] scratchInv = new float[16];
    private final float[] scratchNormal3 = new float[9];
    private final float[] scratchTexMat0 = new float[16];
    private final float[] scratchTexMat1 = new float[16];
    private final double[] drawInvertScratch = new double[32];
    private final boolean[] savedClearColorMask = new boolean[4];
    private final float[] savedClearColor = new float[4];
    private static final int MAX_INDEXED_BLEND_BUFFERS = 64;
    private final int[] savedClearDrawBufs = new int[MAX_DRAW_BUFFERS];
    private boolean[] savedSkyVoidBlend = new boolean[MAX_DRAW_BUFFERS];
    private final int[] scratchStageViewport = new int[4];

    private int gbufferFbo;
    private int depthtex1Fbo;
    private int depthtex1Tex;
    private int ownedDepthScratchFbo;
    private int ownedDepthScratchAttachedTex;
    private boolean depthScratchFboFailed;
    private int ownedDefaultNormalTex;
    private int ownedDefaultSpecularTex;
    private GlCallbacks ownedDefaultPbrTexGl;
    private boolean defaultPbrTexFailed;
    private ByteBuffer scratchTexel4;
    private int ownedSkyVoidVao;
    private int ownedSkyVoidVbo;
    private GlCallbacks ownedSkyVoidGl;
    private boolean skyVoidMeshFailed;
    private boolean skyVoidDrawnThisFrame;
    private int shadowFbo;
    private int shadowResolution = DEFAULT_SHADOW_RESOLUTION;
    private float shadowDistance = DEFAULT_SHADOW_DISTANCE;
    private float shadowIntervalSize = DEFAULT_SHADOW_INTERVAL_SIZE;
    private float sunPathRotationDeg;
    private boolean autoComputeShadowMatrices = true;

    private int viewportWidth = DEFAULT_VIEW_WIDTH;
    private int viewportHeight = DEFAULT_VIEW_HEIGHT;

    private volatile boolean inFrame;
    private volatile boolean inShadowPass;
    private volatile int currentStage = STAGE_NONE;
    private volatile int currentProgram;
    private boolean sawOpaqueStageThisFrame;
    private boolean depthtex1CopiedThisFrame;
    private int depthtex1BlitFailuresThisFrame;
    private boolean depthtex1BlitWarnedThisFrame;
    private long depthtex1CopyCount;

    private int savedFrameFbo;
    private int savedFrameReadFbo;
    private int savedFrameProgram;
    private final int[] savedFrameViewport = new int[4];
    private boolean hasSavedFrameViewport;
    private int activeGbufferFbo;

    private int savedShadowFbo;
    private int savedShadowReadFbo;
    private int savedShadowProgram;
    private final int[] savedShadowViewport = new int[4];
    private boolean hasSavedShadowViewport;

    private int savedStageProgram;
    private int savedStageFbo;
    private int savedStageReadFbo;
    private final int[] savedStageViewport = new int[4];
    private boolean hasSavedStageFbo;
    private boolean standaloneStageBoundFbo;
    private boolean hasSavedStageViewport;
    private boolean stageUsedCustomDrawBuffers;

    private int activeStageProgram;
    private int activeStageFbo;
    private int activeStageResolved = STAGE_NONE;
    private int capturedMainFbo;
    private int prevShadowCapturedMainFbo;
    private boolean hasPrevShadowCapturedMainFbo;
    private int bypassDepth;
    private int uniformsReappliedProgram;
    private boolean geometryDrawnThisFrame;
    private boolean shadowDrawnThisFrame;
    private boolean gbufferClearedThisFrame;
    private long drawsInGbuffer;
    private long redirectedPrograms;
    private long redirectedFbos;
    private long shadowPassesRun;
    private long gbufferPhasesRun;

    private boolean drawScopedSwap;
    private boolean drawScopedSwapExplicit;
    private volatile boolean drawSwapped;
    private int savedDrawVanillaProgram;
    private int lastVanillaProgram;
    private int prevVanillaProgram;
    private boolean lastVanillaProgramKnown;
    private boolean stageFboBound;
    private boolean hasSavedFrameStageFbo;
    private int savedFrameStageDrawFbo;
    private int savedFrameStageReadFbo;
    private volatile boolean renderLevelFboLocked;
    private volatile boolean renderLevelFboLockPending;
    private boolean renderLevelFboBoundByLock;
    private boolean gbufferUsedCustomDrawBuffers;
    private boolean hasRenderLevelSavedFbo;
    private int renderLevelSavedDrawFbo;
    private int renderLevelSavedReadFbo;
    private boolean warnedUnpopulatedUniforms;
    private int drawUniformUploadedProgram;
    private int drawUniformDirtyMask = DIRTY_ALL;
    private boolean hasCapturedChunkOffset;
    private boolean hasCapturedMv;
    private boolean hasCapturedProj;
    private boolean hasCapturedTexMat;
    private boolean hasCapturedColorMod;
    private int capturedSampler0Unit;
    private int capturedSampler1Unit = -1;
    private int capturedSampler2Unit = 2;
    private int probedGbufferFboId = -1;
    private int[] probedGbufferDrawBuffers;
    private boolean probedGbufferHasColor;
    private boolean probedGbufferHasDepth;
    private static volatile Thread blitRestoreHintThread;
    private static int blitRestoreHintRead = -1;
    private static int blitRestoreHintDraw = -1;

    private volatile boolean fastHostStateRestore;
    private GlCallbacks cachedMaxDrawBuffersGl;
    private int cachedMaxDrawBuffers = -1;
    private boolean hasTrackedBoundFbo;
    private int trackedDrawFbo;
    private int trackedReadFbo;
    private int trackedDrawBuffersFbo = -1;
    private int[] trackedDrawBuffers;
    private boolean hasTrackedViewport;
    private int trackedVpX;
    private int trackedVpY;
    private int trackedVpW;
    private int trackedVpH;
    private boolean hasWarmFrameSnapshot;
    private int warmFrameDrawFbo;
    private int warmFrameReadFbo;
    private int warmFrameProgram;
    private boolean hasWarmRenderLevelSnapshot;
    private int warmRenderLevelDrawFbo;
    private int warmRenderLevelReadFbo;
    private volatile BridgeHook bridgeHook;

    /**
     * Creates a disabled bridge with a fresh {@link ShaderFrameUniforms} instance.
     *
     * @param gl OpenGL callback implementation (non-null).
     */
    public ShaderGbufferBridge(GlCallbacks gl) {
        this(gl, new ShaderFrameUniforms(), null);
    }

    /**
     * Creates a disabled bridge using the supplied callbacks, uniform container,
     * and optional diagnostic ring.
     *
     * @param gl OpenGL callback implementation (non-null).
     * @param uniforms reusable per-frame uniform snapshot (non-null).
     * @param diag optional diagnostic ring for warnings (may be {@code null}).
     */
    public ShaderGbufferBridge(GlCallbacks gl, ShaderFrameUniforms uniforms, HostDiagRing diag) {
        this.gl = Objects.requireNonNull(gl, "gl");
        this.uniforms = Objects.requireNonNull(uniforms, "uniforms");
        this.diag = diag;
        Arrays.fill(this.stageAlphaTestRef, Float.NaN);
        invalidateProgramUniformCache();
        resetTextureMatrices();
    }

    // -----------------------------------------------------------------------
    // Stage metadata, fallback chain, and render-type classification
    // -----------------------------------------------------------------------

    /**
     * Returns the immediate parent stage in the OptiFine/Iris fallback chain,
     * or {@link #STAGE_NONE} for root or unknown stages.
     *
     * <p>Follows {@code stage_fallback_name} in {@code packages/core/glsl/pass_graph.blood},
     * with {@code shadow_water -> shadow_solid -> shadow},
     * {@code shadow_entities -> shadow}, and
     * {@code gbuffers_water -> gbuffers_terrain -> gbuffers_textured_lit -> gbuffers_textured -> gbuffers_basic}.
     */
    public static int fallbackParent(int stage) {
        switch (stage) {
            case STAGE_SHADOW_WATER:
                return STAGE_SHADOW_SOLID;
            case STAGE_SHADOW_SOLID:
            case STAGE_SHADOW_CUTOUT:
            case STAGE_SHADOW_ENTITIES:
                return STAGE_SHADOW;
            case STAGE_GBUFFERS_HAND_WATER:
                return STAGE_GBUFFERS_WATER;
            case STAGE_GBUFFERS_WATER:
            case STAGE_GBUFFERS_DAMAGEDBLOCK:
            case STAGE_GBUFFERS_BLOCK:
                return STAGE_GBUFFERS_TERRAIN;
            case STAGE_GBUFFERS_TERRAIN:
            case STAGE_GBUFFERS_ITEM:
            case STAGE_GBUFFERS_ENTITIES:
            case STAGE_GBUFFERS_WEATHER:
            case STAGE_GBUFFERS_HAND:
                return STAGE_GBUFFERS_TEXTURED_LIT;
            case STAGE_GBUFFERS_TEXTURED_LIT:
            case STAGE_GBUFFERS_SKYTEXTURED:
            case STAGE_GBUFFERS_CLOUDS:
            case STAGE_GBUFFERS_BEACONBEAM:
            case STAGE_GBUFFERS_ARMOR_GLINT:
                return STAGE_GBUFFERS_TEXTURED;
            case STAGE_GBUFFERS_TEXTURED:
            case STAGE_GBUFFERS_SKYBASIC:
                return STAGE_GBUFFERS_BASIC;
            default:
                return STAGE_NONE;
        }
    }

    /**
     * Resolves the first populated OpenGL program ID ({@code > 0}) along the
     * OptiFine/Iris fallback chain starting at {@code stage}. Returns {@code 0}
     * when {@code stagePrograms} is {@code null}, {@code stage} is invalid, or
     * no program in the chain is populated.
     */
    public static int resolveProgramId(int stage, int[] stagePrograms) {
        int resolvedStage = resolveStageId(stage, stagePrograms);
        return resolvedStage > STAGE_NONE ? stagePrograms[resolvedStage] : 0;
    }

    /**
     * Resolves the canonical {@code STAGE_*} ID providing the program for
     * {@code stage} via {@link #fallbackParent(int)}, or {@link #STAGE_NONE}
     * if none is populated ({@code > 0}). Performs zero allocations.
     */
    public static int resolveStageId(int stage, int[] stagePrograms) {
        return resolveStageId(stage, stagePrograms, false);
    }

    /**
     * Resolves the canonical {@code STAGE_*} ID providing the program for
     * {@code stage}. When {@code fullyResolved} is {@code true}, returns
     * {@link #STAGE_NONE} directly whenever {@code stagePrograms[stage] <= 0}
     * without walking {@link #fallbackParent(int)}. Performs zero allocations.
     */
    public static int resolveStageId(int stage, int[] stagePrograms, boolean fullyResolved) {
        if (stagePrograms == null || !isValidStage(stage)) {
            return STAGE_NONE;
        }
        if (fullyResolved) {
            return (stage < stagePrograms.length && stagePrograms[stage] > 0) ? stage : STAGE_NONE;
        }
        int cur = stage;
        for (int hops = 0; hops < STAGE_TABLE_SIZE; hops++) {
            if (cur < stagePrograms.length && stagePrograms[cur] > 0) {
                return cur;
            }
            cur = fallbackParent(cur);
            if (!isValidStage(cur)) {
                return STAGE_NONE;
            }
        }
        return STAGE_NONE;
    }

    /**
     * Resolves the canonical {@code STAGE_*} ID providing the program for
     * {@code stage} using the current stage table, honoring
     * {@link #isStageProgramsFullyResolved()}.
     */
    public int resolveStageId(int stage) {
        return resolveStageId(stage, this.stagePrograms, this.stageProgramsFullyResolved);
    }

    /** Returns the canonical OptiFine/Iris stage name for {@code stage}. */
    public static String stageName(int stage) {
        switch (stage) {
            case STAGE_NONE: return "none";
            case STAGE_SHADOW: return "shadow";
            case STAGE_SHADOW_SOLID: return "shadow_solid";
            case STAGE_SHADOW_CUTOUT: return "shadow_cutout";
            case STAGE_SHADOW_WATER: return "shadow_water";
            case STAGE_SHADOW_ENTITIES: return "shadow_entities";
            case STAGE_GBUFFERS_BASIC: return "gbuffers_basic";
            case STAGE_GBUFFERS_SKYBASIC: return "gbuffers_skybasic";
            case STAGE_GBUFFERS_SKYTEXTURED: return "gbuffers_skytextured";
            case STAGE_GBUFFERS_CLOUDS: return "gbuffers_clouds";
            case STAGE_GBUFFERS_TERRAIN: return "gbuffers_terrain";
            case STAGE_GBUFFERS_DAMAGEDBLOCK: return "gbuffers_damagedblock";
            case STAGE_GBUFFERS_BLOCK: return "gbuffers_block";
            case STAGE_GBUFFERS_BEACONBEAM: return "gbuffers_beaconbeam";
            case STAGE_GBUFFERS_ITEM: return "gbuffers_item";
            case STAGE_GBUFFERS_ENTITIES: return "gbuffers_entities";
            case STAGE_GBUFFERS_ARMOR_GLINT: return "gbuffers_armor_glint";
            case STAGE_GBUFFERS_WEATHER: return "gbuffers_weather";
            case STAGE_GBUFFERS_HAND: return "gbuffers_hand";
            case STAGE_GBUFFERS_WATER: return "gbuffers_water";
            case STAGE_GBUFFERS_HAND_WATER: return "gbuffers_hand_water";
            case STAGE_GBUFFERS_TEXTURED: return "gbuffers_textured";
            case STAGE_GBUFFERS_TEXTURED_LIT: return "gbuffers_textured_lit";
            default: return "unknown";
        }
    }

    /** Returns {@code true} when {@code stage} is one of the shadow-pass stages. */
    public static boolean isShadowStage(int stage) {
        return stage >= STAGE_SHADOW && stage <= STAGE_SHADOW_ENTITIES;
    }

    /** Returns {@code true} when {@code stage} is one of the {@code gbuffers_*} stages. */
    public static boolean isGbufferStage(int stage) {
        return stage >= STAGE_GBUFFERS_BASIC && stage <= STAGE_GBUFFERS_TEXTURED_LIT;
    }

    /** Returns {@code true} when {@code stage} is a defined non-empty stage ID. */
    public static boolean isValidStage(int stage) {
        return isShadowStage(stage) || isGbufferStage(stage);
    }

    /**
     * Returns the default Iris/OptiFine {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23})
     * for a canonical {@code STAGE_*} ID when no fine-grained override is active.
     */
    public static int defaultRenderStageForGbufferStage(int stage) {
        switch (stage) {
            case STAGE_SHADOW_SOLID:
            case STAGE_GBUFFERS_TERRAIN:
                return MC_RENDER_STAGE_TERRAIN_SOLID;
            case STAGE_SHADOW_CUTOUT:
                return MC_RENDER_STAGE_TERRAIN_CUTOUT;
            case STAGE_SHADOW_WATER:
            case STAGE_GBUFFERS_WATER:
                return MC_RENDER_STAGE_TERRAIN_TRANSLUCENT;
            case STAGE_SHADOW_ENTITIES:
            case STAGE_GBUFFERS_ENTITIES:
            case STAGE_GBUFFERS_ITEM:
            case STAGE_GBUFFERS_ARMOR_GLINT:
                return MC_RENDER_STAGE_ENTITIES;
            case STAGE_GBUFFERS_SKYBASIC:
                return MC_RENDER_STAGE_SKY;
            case STAGE_GBUFFERS_SKYTEXTURED:
                return MC_RENDER_STAGE_CUSTOM_SKY;
            case STAGE_GBUFFERS_CLOUDS:
                return MC_RENDER_STAGE_CLOUDS;
            case STAGE_GBUFFERS_DAMAGEDBLOCK:
                return MC_RENDER_STAGE_DESTROY;
            case STAGE_GBUFFERS_BLOCK:
            case STAGE_GBUFFERS_BEACONBEAM:
                return MC_RENDER_STAGE_BLOCK_ENTITIES;
            case STAGE_GBUFFERS_WEATHER:
                return MC_RENDER_STAGE_RAIN_SNOW;
            case STAGE_GBUFFERS_HAND:
                return MC_RENDER_STAGE_HAND_SOLID;
            case STAGE_GBUFFERS_HAND_WATER:
                return MC_RENDER_STAGE_HAND_TRANSLUCENT;
            case STAGE_GBUFFERS_TEXTURED:
            case STAGE_GBUFFERS_TEXTURED_LIT:
                return MC_RENDER_STAGE_PARTICLES;
            case STAGE_GBUFFERS_BASIC:
            case STAGE_SHADOW:
            case STAGE_NONE:
            default:
                return MC_RENDER_STAGE_NONE;
        }
    }

    /**
     * Maps a Minecraft {@code RenderType}, {@code RenderPipeline}, or shader stage name to its
     * fine-grained {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23}), falling back to
     * {@link #defaultRenderStageForGbufferStage(int)} for {@code fallbackStage} when the name does
     * not identify a more specific sub-layer (for example {@code cutout_mipped}, {@code cutout},
     * or {@code tripwire}). Performs zero heap allocations.
     */
    public static int renderStageForRenderType(String renderTypeName, int fallbackStage) {
        long range = normalizeRenderTypeRange(renderTypeName, true);
        if (range < 0L) {
            return defaultRenderStageForGbufferStage(fallbackStage);
        }
        int start = (int) (range >>> 32);
        int end = (int) range;

        if (eqAscii(renderTypeName, start, end, "cutout_mipped")
                || eqAscii(renderTypeName, start, end, "cutout_mipped_all")
                || eqAscii(renderTypeName, start, end, "terrain_cutout_mip")
                || eqAscii(renderTypeName, start, end, "terrain_cutout_mipped")) {
            return MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED;
        }
        if (eqAscii(renderTypeName, start, end, "cutout")
                || eqAscii(renderTypeName, start, end, "cutout_terrain")
                || eqAscii(renderTypeName, start, end, "terrain_cutout")
                || eqAscii(renderTypeName, start, end, "shadow_cutout")) {
            return MC_RENDER_STAGE_TERRAIN_CUTOUT;
        }
        if (eqAscii(renderTypeName, start, end, "tripwire")
                || eqAscii(renderTypeName, start, end, "tripwire_terrain")) {
            return MC_RENDER_STAGE_TRIPWIRE;
        }
        if (eqAscii(renderTypeName, start, end, "solid")
                || eqAscii(renderTypeName, start, end, "solid_terrain")
                || eqAscii(renderTypeName, start, end, "terrain")
                || eqAscii(renderTypeName, start, end, "terrain_solid")
                || eqAscii(renderTypeName, start, end, "opaque")) {
            return MC_RENDER_STAGE_TERRAIN_SOLID;
        }
        if (eqAscii(renderTypeName, start, end, "translucent")
                || eqAscii(renderTypeName, start, end, "translucent_terrain")
                || eqAscii(renderTypeName, start, end, "translucent_moving_block")
                || eqAscii(renderTypeName, start, end, "water")
                || eqAscii(renderTypeName, start, end, "translucent_water")) {
            return MC_RENDER_STAGE_TERRAIN_TRANSLUCENT;
        }
        if (eqAscii(renderTypeName, start, end, "crumbling")
                || eqAscii(renderTypeName, start, end, "damagedblock")
                || eqAscii(renderTypeName, start, end, "damaged_block")
                || eqAscii(renderTypeName, start, end, "block_breaking")) {
            return MC_RENDER_STAGE_DESTROY;
        }
        if (eqAscii(renderTypeName, start, end, "stars")) {
            return MC_RENDER_STAGE_STARS;
        }
        if (eqAscii(renderTypeName, start, end, "sunrise_sunset")
                || eqAscii(renderTypeName, start, end, "sunset")) {
            return MC_RENDER_STAGE_SUNSET;
        }
        if (eqAscii(renderTypeName, start, end, "dark_sky")
                || eqAscii(renderTypeName, start, end, "void")) {
            return MC_RENDER_STAGE_VOID;
        }
        if (eqAscii(renderTypeName, start, end, "sun")) {
            return MC_RENDER_STAGE_SUN;
        }
        if (eqAscii(renderTypeName, start, end, "moon")) {
            return MC_RENDER_STAGE_MOON;
        }
        if (eqAscii(renderTypeName, start, end, "sky")
                || eqAscii(renderTypeName, start, end, "skybasic")
                || eqAscii(renderTypeName, start, end, "sky_basic")) {
            return MC_RENDER_STAGE_SKY;
        }
        if (eqAscii(renderTypeName, start, end, "skytextured")
                || eqAscii(renderTypeName, start, end, "sky_textured")
                || eqAscii(renderTypeName, start, end, "custom_sky")
                || eqAscii(renderTypeName, start, end, "end_sky")) {
            return MC_RENDER_STAGE_CUSTOM_SKY;
        }
        if (eqAscii(renderTypeName, start, end, "world_border")
                || eqAscii(renderTypeName, start, end, "worldborder")) {
            return MC_RENDER_STAGE_WORLD_BORDER;
        }
        if (eqAscii(renderTypeName, start, end, "outline")
                || eqAscii(renderTypeName, start, end, "secondary_block_outline")
                || eqAscii(renderTypeName, start, end, "lines")
                || eqAscii(renderTypeName, start, end, "line_strip")) {
            return MC_RENDER_STAGE_OUTLINE;
        }
        if (eqAscii(renderTypeName, start, end, "debug")
                || startsWithAscii(renderTypeName, start, end, "debug_")) {
            return MC_RENDER_STAGE_DEBUG;
        }
        if (startsWithAscii(renderTypeName, start, end, "clouds")
                || eqAscii(renderTypeName, start, end, "flat_clouds")
                || eqAscii(renderTypeName, start, end, "fancy_clouds")) {
            return MC_RENDER_STAGE_CLOUDS;
        }
        if (startsWithAscii(renderTypeName, start, end, "weather")
                || eqAscii(renderTypeName, start, end, "rain")
                || eqAscii(renderTypeName, start, end, "snow")) {
            return MC_RENDER_STAGE_RAIN_SNOW;
        }
        if (eqAscii(renderTypeName, start, end, "hand_water")
                || eqAscii(renderTypeName, start, end, "translucent_hand")) {
            return MC_RENDER_STAGE_HAND_TRANSLUCENT;
        }
        if (eqAscii(renderTypeName, start, end, "hand")) {
            return MC_RENDER_STAGE_HAND_SOLID;
        }
        if (startsWithAscii(renderTypeName, start, end, "particle")
                || eqAscii(renderTypeName, start, end, "opaque_particle")
                || eqAscii(renderTypeName, start, end, "translucent_particle")
                || eqAscii(renderTypeName, start, end, "textured_lit")) {
            return MC_RENDER_STAGE_PARTICLES;
        }
        return defaultRenderStageForGbufferStage(fallbackStage);
    }

    private static long normalizeRenderTypeRange(String name, boolean stripGbuffers) {
        if (name == null) {
            return -1L;
        }
        int start = 0;
        int end = name.length();
        while (start < end && name.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && name.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start >= end) {
            return -1L;
        }
        if (startsWithAscii(name, start, end, "rendertype[")) {
            start += "rendertype[".length();
            for (int i = start; i < end; i++) {
                char c = name.charAt(i);
                if (c == ':' || c == ',' || c == ']') {
                    end = i;
                    break;
                }
            }
        } else {
            int colon = name.indexOf(':', start);
            if (colon >= start && colon < end) {
                start = colon + 1;
            }
        }
        int slash = name.lastIndexOf('/', end - 1);
        if (slash >= start && slash < end) {
            start = slash + 1;
        }
        if (startsWithAscii(name, start, end, "rendertype_")) {
            start += "rendertype_".length();
        }
        if (stripGbuffers && startsWithAscii(name, start, end, "gbuffers_")) {
            start += "gbuffers_".length();
        }
        return start < end ? ((((long) start) << 32) | (end & 0xFFFFFFFFL)) : -1L;
    }

    /**
     * Returns {@code true} when {@code stage} writes opaque world/entity depth
     * prior to translucent water/hand rendering (triggering a {@code depthtex1}
     * snapshot on subsequent entry into a translucent water stage).
     */
    public static boolean isOpaqueGbufferStage(int stage) {
        switch (stage) {
            case STAGE_GBUFFERS_TERRAIN:
            case STAGE_GBUFFERS_DAMAGEDBLOCK:
            case STAGE_GBUFFERS_BLOCK:
            case STAGE_GBUFFERS_BEACONBEAM:
            case STAGE_GBUFFERS_ITEM:
            case STAGE_GBUFFERS_ENTITIES:
            case STAGE_GBUFFERS_ARMOR_GLINT:
            case STAGE_GBUFFERS_HAND:
            case STAGE_GBUFFERS_BASIC:
            case STAGE_GBUFFERS_TEXTURED:
            case STAGE_GBUFFERS_TEXTURED_LIT:
                return true;
            default:
                return false;
        }
    }

    /**
     * Returns {@code true} for translucent water stages that sample pre-translucent
     * depth ({@link #STAGE_GBUFFERS_WATER} and {@link #STAGE_GBUFFERS_HAND_WATER}).
     */
    public static boolean isTranslucentWaterStage(int stage) {
        return stage == STAGE_GBUFFERS_WATER || stage == STAGE_GBUFFERS_HAND_WATER;
    }

    /**
     * Maps a Minecraft 1.21.1 {@code RenderType} name (for example {@code "solid"},
     * {@code "entity_cutout_no_cull"}, {@code "beacon_beam"}) or a Minecraft 26.1.2
     * {@code RenderPipeline} location (for example {@code "minecraft:pipeline/solid"},
     * {@code "minecraft:pipeline/translucent_terrain"}) to its canonical
     * {@code STAGE_GBUFFERS_*} constant, or {@link #STAGE_NONE} when unknown or GUI.
     *
     * <p>Performs zero heap allocations by scanning index slices with ASCII
     * case-insensitive matching.
     */
    public static int classifyRenderTypeName(String name) {
        return classifyRenderTypeName(name, false);
    }

    /**
     * Returns the canonical vanilla {@code alphaTestRef} cutoff for a Minecraft
     * {@code RenderType}, {@code RenderPipeline}, or OptiFine/Iris cutout stage
     * name: {@code 0.5} for mipped cutout ({@code cutout_mipped},
     * {@code gbuffers_terrain_cutout_mip}), {@code 0.1} for non-mipped cutout
     * ({@code cutout}, {@code gbuffers_terrain_cutout}, {@code entity_cutout*}),
     * and {@code 0.0} otherwise. Performs zero heap allocations.
     */
    public static float defaultAlphaTestRef(String name) {
        if (name == null) {
            return 0.0f;
        }
        int start = 0;
        int end = name.length();
        while (start < end && name.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && name.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start >= end) {
            return 0.0f;
        }
        if (startsWithAscii(name, start, end, "rendertype[")) {
            start += "rendertype[".length();
            for (int i = start; i < end; i++) {
                char c = name.charAt(i);
                if (c == ':' || c == ',' || c == ']') {
                    end = i;
                    break;
                }
            }
        } else {
            int colon = name.indexOf(':', start);
            if (colon >= start && colon < end) {
                start = colon + 1;
            }
        }
        int slash = name.lastIndexOf('/', end - 1);
        if (slash >= start && slash < end) {
            start = slash + 1;
        }
        if (startsWithAscii(name, start, end, "rendertype_")) {
            start += "rendertype_".length();
        }
        if (startsWithAscii(name, start, end, "gbuffers_")) {
            start += "gbuffers_".length();
        }
        if (eqAscii(name, start, end, "cutout_mipped")
                || eqAscii(name, start, end, "cutout_mipped_all")
                || eqAscii(name, start, end, "terrain_cutout_mip")
                || eqAscii(name, start, end, "terrain_cutout_mipped")) {
            return DEFAULT_ALPHA_TEST_REF_CUTOUT_MIPPED;
        }
        if (eqAscii(name, start, end, "cutout")
                || eqAscii(name, start, end, "cutout_terrain")
                || eqAscii(name, start, end, "terrain_cutout")
                || eqAscii(name, start, end, "shadow_cutout")
                || startsWithAscii(name, start, end, "entity_cutout")
                || eqAscii(name, start, end, "entity_smooth_cutout")
                || startsWithAscii(name, start, end, "armor_cutout")
                || eqAscii(name, start, end, "entity_alpha")
                || eqAscii(name, start, end, "entity_decal")
                || eqAscii(name, start, end, "crumbling")
                || eqAscii(name, start, end, "damagedblock")
                || eqAscii(name, start, end, "damaged_block")
                || eqAscii(name, start, end, "tripwire")
                || eqAscii(name, start, end, "tripwire_terrain")) {
            return DEFAULT_ALPHA_TEST_REF_CUTOUT;
        }
        return 0.0f;
    }

    /**
     * Maps a Minecraft 1.21.1 {@code RenderType} name or 26.1.2
     * {@code RenderPipeline} location to its canonical stage constant for either
     * the G-buffer pass ({@code shadowPass == false}) or the shadow pass
     * ({@code shadowPass == true}). Performs zero heap allocations.
     */
    public static int classifyRenderTypeName(String name, boolean shadowPass) {
        if (name == null) {
            return STAGE_NONE;
        }
        int start = 0;
        int end = name.length();
        while (start < end && name.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && name.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start >= end) {
            return STAGE_NONE;
        }

        // Unwrap RenderType.toString() form such as "RenderType[solid:composite(...)]".
        if (startsWithAscii(name, start, end, "rendertype[")) {
            start += "rendertype[".length();
            for (int i = start; i < end; i++) {
                char c = name.charAt(i);
                if (c == ':' || c == ',' || c == ']') {
                    end = i;
                    break;
                }
            }
        } else {
            // Strip resource namespace such as "minecraft:" or "modid:".
            int colon = name.indexOf(':', start);
            if (colon >= start && colon < end) {
                start = colon + 1;
            }
        }

        // Take trailing path segment (e.g. "pipeline/solid" -> "solid").
        int slash = name.lastIndexOf('/', end - 1);
        if (slash >= start && slash < end) {
            start = slash + 1;
        }

        // Strip optional "rendertype_" prefix from core shader names.
        if (startsWithAscii(name, start, end, "rendertype_")) {
            start += "rendertype_".length();
        }

        if (start >= end) {
            return STAGE_NONE;
        }

        // Exclude 2D GUI/HUD and fullscreen blit pipelines.
        if (startsWithAscii(name, start, end, "gui")
                || eqAscii(name, start, end, "vignette")
                || eqAscii(name, start, end, "crosshair")
                || startsWithAscii(name, start, end, "blit")) {
            return STAGE_NONE;
        }

        // Check glint before entity_ and armor_ so entity_glint/armor_glint map cleanly.
        if (startsWithAscii(name, start, end, "glint")
                || startsWithAscii(name, start, end, "entity_glint")
                || startsWithAscii(name, start, end, "armor_glint")
                || startsWithAscii(name, start, end, "armor_entity_glint")
                || eqAscii(name, start, end, "direct_glint")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_ARMOR_GLINT;
        }

        // Particles before translucent so translucent_particle maps to textured_lit.
        if (startsWithAscii(name, start, end, "particle")
                || eqAscii(name, start, end, "opaque_particle")
                || eqAscii(name, start, end, "translucent_particle")
                || eqAscii(name, start, end, "textured_lit")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_TEXTURED_LIT;
        }

        // Hand stages before generic translucent.
        if (eqAscii(name, start, end, "hand_water")
                || eqAscii(name, start, end, "translucent_hand")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_HAND_WATER;
        }
        if (eqAscii(name, start, end, "hand")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_HAND;
        }

        // Terrain solid and cutout layers.
        if (eqAscii(name, start, end, "solid")
                || eqAscii(name, start, end, "solid_terrain")
                || eqAscii(name, start, end, "terrain")
                || eqAscii(name, start, end, "terrain_solid")) {
            return shadowPass ? STAGE_SHADOW_SOLID : STAGE_GBUFFERS_TERRAIN;
        }
        if (eqAscii(name, start, end, "cutout_mipped")
                || eqAscii(name, start, end, "cutout")
                || eqAscii(name, start, end, "cutout_terrain")
                || startsWithAscii(name, start, end, "terrain_cutout")) {
            return shadowPass ? STAGE_SHADOW_CUTOUT : STAGE_GBUFFERS_TERRAIN;
        }

        // Translucent terrain / water / tripwire.
        if (eqAscii(name, start, end, "translucent")
                || eqAscii(name, start, end, "translucent_terrain")
                || eqAscii(name, start, end, "translucent_moving_block")
                || eqAscii(name, start, end, "tripwire")
                || eqAscii(name, start, end, "tripwire_terrain")
                || eqAscii(name, start, end, "water")
                || eqAscii(name, start, end, "translucent_water")) {
            return shadowPass ? STAGE_SHADOW_WATER : STAGE_GBUFFERS_WATER;
        }

        // Block breaking overlay.
        if (eqAscii(name, start, end, "crumbling")
                || eqAscii(name, start, end, "damagedblock")
                || eqAscii(name, start, end, "damaged_block")
                || eqAscii(name, start, end, "block_breaking")) {
            return shadowPass ? STAGE_SHADOW_CUTOUT : STAGE_GBUFFERS_DAMAGEDBLOCK;
        }

        // Beacon beam.
        if (startsWithAscii(name, start, end, "beacon_beam")
                || eqAscii(name, start, end, "beaconbeam")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_BEACONBEAM;
        }

        // Weather (rain and snow).
        if (startsWithAscii(name, start, end, "weather")
                || eqAscii(name, start, end, "rain")
                || eqAscii(name, start, end, "snow")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_WEATHER;
        }

        // Clouds.
        if (startsWithAscii(name, start, end, "clouds")
                || eqAscii(name, start, end, "flat_clouds")
                || eqAscii(name, start, end, "fancy_clouds")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_CLOUDS;
        }

        // Items.
        if (eqAscii(name, start, end, "item")
                || eqAscii(name, start, end, "items")
                || startsWithAscii(name, start, end, "item_entity")) {
            return shadowPass ? STAGE_SHADOW_ENTITIES : STAGE_GBUFFERS_ITEM;
        }

        // Entities, armor, eyes, energy swirls, and leashes.
        if (eqAscii(name, start, end, "entity_solid")
                || startsWithAscii(name, start, end, "entity_solid_")
                || startsWithAscii(name, start, end, "entity_cutout")
                || startsWithAscii(name, start, end, "entity_smooth_cutout")
                || startsWithAscii(name, start, end, "entity_translucent")
                || eqAscii(name, start, end, "entity_no_outline")
                || eqAscii(name, start, end, "entity_decal")
                || eqAscii(name, start, end, "entity_shadow")
                || eqAscii(name, start, end, "entity_alpha")
                || eqAscii(name, start, end, "entities")
                || startsWithAscii(name, start, end, "armor_cutout")
                || startsWithAscii(name, start, end, "armor_decal")
                || eqAscii(name, start, end, "armor_translucent")
                || eqAscii(name, start, end, "eyes")
                || eqAscii(name, start, end, "energy_swirl")
                || eqAscii(name, start, end, "breeze_wind")
                || eqAscii(name, start, end, "dragon_explosion_alpha")
                || eqAscii(name, start, end, "leash")) {
            return shadowPass ? STAGE_SHADOW_ENTITIES : STAGE_GBUFFERS_ENTITIES;
        }

        // Block entities and portal surfaces.
        if (eqAscii(name, start, end, "block")
                || startsWithAscii(name, start, end, "block_entity")
                || eqAscii(name, start, end, "end_portal")
                || eqAscii(name, start, end, "end_gateway")
                || eqAscii(name, start, end, "end_cube")
                || startsWithAscii(name, start, end, "banner")
                || startsWithAscii(name, start, end, "sign")
                || eqAscii(name, start, end, "chest")
                || eqAscii(name, start, end, "bed")
                || eqAscii(name, start, end, "shulker_box")
                || eqAscii(name, start, end, "conduit")
                || eqAscii(name, start, end, "bell")
                || eqAscii(name, start, end, "decorated_pot")
                || eqAscii(name, start, end, "skull")) {
            return shadowPass ? STAGE_SHADOW_SOLID : STAGE_GBUFFERS_BLOCK;
        }

        // Sky (untextured and textured).
        if (eqAscii(name, start, end, "sky")
                || eqAscii(name, start, end, "skybasic")
                || eqAscii(name, start, end, "sky_basic")
                || eqAscii(name, start, end, "stars")
                || eqAscii(name, start, end, "sunrise_sunset")
                || eqAscii(name, start, end, "end_flash")
                || eqAscii(name, start, end, "dark_sky")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_SKYBASIC;
        }
        if (eqAscii(name, start, end, "skytextured")
                || eqAscii(name, start, end, "sky_textured")
                || eqAscii(name, start, end, "celestial")
                || eqAscii(name, start, end, "end_sky")
                || eqAscii(name, start, end, "sun")
                || eqAscii(name, start, end, "moon")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_SKYTEXTURED;
        }

        // In-world text (signs, nameplates, display entities).
        if (eqAscii(name, start, end, "text")
                || startsWithAscii(name, start, end, "text_")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_TEXTURED_LIT;
        }

        // Textured unlit geometry.
        if (eqAscii(name, start, end, "textured")
                || eqAscii(name, start, end, "world_border")
                || eqAscii(name, start, end, "worldborder")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_TEXTURED;
        }

        // Basic untextured geometry (lines, outlines, lightning, water mask, debug).
        if (eqAscii(name, start, end, "basic")
                || eqAscii(name, start, end, "lines")
                || eqAscii(name, start, end, "line_strip")
                || eqAscii(name, start, end, "secondary_block_outline")
                || eqAscii(name, start, end, "outline")
                || eqAscii(name, start, end, "lightning")
                || startsWithAscii(name, start, end, "dragon_rays")
                || eqAscii(name, start, end, "water_mask")
                || startsWithAscii(name, start, end, "debug_")) {
            return shadowPass ? STAGE_NONE : STAGE_GBUFFERS_BASIC;
        }

        return STAGE_NONE;
    }

    // -----------------------------------------------------------------------
    // Configuration and accessors
    // -----------------------------------------------------------------------

    /** Returns whether the bridge is currently enabled. */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Disables the bridge, restores any active frame/shadow/stage OpenGL bindings on the
     * owning render thread, clears {@code interceptActive}, and resets per-frame
     * {@code geometryDrawnThisFrame} and {@code shadowDrawnThisFrame} flags.
     */
    public void applyDisabled() {
        setEnabled(false);
    }

    /**
     * Enables or disables the bridge. When disabled while idle, makes zero OpenGL calls
     * and zero allocations. When disabled mid-frame (or during an active shadow pass or
     * stage) on the owning render thread, restores saved framebuffers, viewport, and
     * program before clearing flags so host OpenGL bindings are never left stranded. If
     * called from a different thread while active, clears {@code enabled} and
     * {@code interceptActive} immediately and defers OpenGL restoration to the owning
     * thread's matching {@code end*} call.
     */
    public void setEnabled(boolean enabled) {
        if (!enabled) {
            interceptActive = false;
            boolean needUnwind = false;
            boolean deferredOffThread = false;
            boolean shouldDetach = false;
            boolean hadRenderLevelLock;
            Thread self = Thread.currentThread();
            synchronized (lifecycleLock) {
                interceptActive = false;
                hadRenderLevelLock = renderLevelFboLocked || renderLevelFboLockPending;
                renderLevelFboLocked = false;
                renderLevelFboLockPending = false;
                boolean active = enteringScope || inFrame || inShadowPass || currentStage != STAGE_NONE || hasRenderLevelSavedFbo;
                if (active) {
                    Thread owner = this.frameThread;
                    if (owner == null || owner == self) {
                        this.enabled = false;
                        this.pendingDisableRestore = true;
                        activeStageProgram = 0;
                        activeStageFbo = 0;
                        activeStageResolved = STAGE_NONE;
                        uniformsReappliedProgram = 0;
                        geometryDrawnThisFrame = false;
                        shadowDrawnThisFrame = false;
                        needUnwind = !enteringScope;
                        shouldDetach = !needUnwind;
                        if (shouldDetach) {
                            clearDisabledPackState();
                        }
                    } else {
                        this.enabled = false;
                        this.pendingDisableRestore = true;
                        deferredOffThread = true;
                    }
                } else {
                    this.enabled = false;
                    clearAllStateFlagsLocked();
                    shouldDetach = true;
                }
            }
            if (deferredOffThread) {
                logWarn(diag, "GBUFFER_DISABLE_OFF_THREAD",
                        "setEnabled(false) called off the active render thread; deferring GL restore");
                return;
            }
            if (needUnwind) {
                unwindActiveStateOnDisable();
                synchronized (lifecycleLock) {
                    if (!this.enabled) {
                        clearAllStateFlagsLocked();
                        shouldDetach = true;
                    } else if (!enteringScope && !inFrame && !inShadowPass && currentStage == STAGE_NONE) {
                        this.pendingDisableRestore = false;
                    }
                }
            } else if (hadRenderLevelLock) {
                BridgeHook.setRenderLevelLockState(this, false, false);
            }
            if (shouldDetach && this.bridgeHook != null && !this.enabled) {
                BridgeHook.detach(this);
            }
            return;
        }
        synchronized (lifecycleLock) {
            this.pendingDisableRestore = false;
            this.warnedUnpopulatedUniforms = false;
            this.enabled = true;
        }
        BridgeHook.reattachIfListenerPresent(this);
    }

    private void unwindActiveStateOnDisable() {
        synchronized (lifecycleLock) {
            this.pendingDisableRestore = true;
        }
        try {
            if (inFrame) {
                endFrame();
            } else if (inShadowPass) {
                endShadowPass();
            } else if (currentStage != STAGE_NONE) {
                endStage();
                if (hasRenderLevelSavedFbo) {
                    endRenderLevel();
                }
            } else if (hasRenderLevelSavedFbo) {
                endRenderLevel();
            }
            if (waterEntityAttribActive) {
                bypassDepth++;
                try {
                    rethrowIfPresent(restoreWaterEntityAttribIfNeeded("disable", null));
                } finally {
                    bypassDepth--;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "GBUFFER_DISABLE_RESTORE_FAILED",
                    "Failed restoring GL state while disabling ShaderGbufferBridge: " + t);
        } finally {
            synchronized (lifecycleLock) {
                if (!enteringScope && !inFrame && !inShadowPass && currentStage == STAGE_NONE) {
                    this.pendingDisableRestore = false;
                }
            }
        }
    }

    private void clearAllStateFlags() {
        synchronized (lifecycleLock) {
            clearAllStateFlagsLocked();
        }
    }

    private void clearAllStateFlagsLocked() {
        currentProgram = 0;
        sawOpaqueStageThisFrame = false;
        depthtex1CopiedThisFrame = false;
        depthtex1BlitFailuresThisFrame = 0;
        depthtex1BlitWarnedThisFrame = false;
        hasSavedFrameViewport = false;
        hasSavedShadowViewport = false;
        hasSavedStageFbo = false;
        standaloneStageBoundFbo = false;
        hasSavedStageViewport = false;
        stageUsedCustomDrawBuffers = false;
        activeGbufferFbo = 0;
        interceptActive = false;
        activeStageProgram = 0;
        activeStageFbo = 0;
        activeStageResolved = STAGE_NONE;
        capturedMainFbo = 0;
        prevShadowCapturedMainFbo = 0;
        hasPrevShadowCapturedMainFbo = false;
        uniformsReappliedProgram = 0;
        geometryDrawnThisFrame = false;
        shadowDrawnThisFrame = false;
        gbufferClearedThisFrame = false;
        drawsInGbuffer = 0L;
        drawSwapped = false;
        waterEntityAttribActive = false;
        savedDrawVanillaProgram = 0;
        lastVanillaProgram = 0;
        prevVanillaProgram = 0;
        lastVanillaProgramKnown = false;
        stageFboBound = false;
        hasSavedFrameStageFbo = false;
        savedFrameStageDrawFbo = 0;
        savedFrameStageReadFbo = 0;
        renderLevelFboLocked = false;
        renderLevelFboLockPending = false;
        renderLevelFboBoundByLock = false;
        gbufferUsedCustomDrawBuffers = false;
        hasRenderLevelSavedFbo = false;
        renderLevelSavedDrawFbo = 0;
        renderLevelSavedReadFbo = 0;
        clearWarmHostSnapshots();
        clearDisabledPackState();
        pendingDisableRestore = false;
        frameThread = null;
        enteringScope = false;
        currentStage = STAGE_NONE;
        inShadowPass = false;
        inFrame = false;
    }

    /** Returns the reusable per-frame uniform snapshot owned by this bridge. */
    public ShaderFrameUniforms getUniforms() {
        return uniforms;
    }

    /** Configures G-buffer, {@code depthtex1}, and shadow FBO handles plus shadow resolution. */
    public void configureFramebuffers(int gbufferFbo, int depthtex1Fbo, int shadowFbo, int shadowResolution) {
        if (gbufferFbo < 0 || depthtex1Fbo < 0 || shadowFbo < 0) {
            throw new IllegalArgumentException("Framebuffer IDs must be non-negative");
        }
        setShadowResolution(shadowResolution);
        // Always invalidate cached attachment probes because OpenGL may recycle an integer
        // framebuffer handle with a different attachment layout across pack switches.
        invalidateGbufferAttachmentCache();
        this.gbufferFbo = gbufferFbo;
        this.depthtex1Fbo = depthtex1Fbo;
        this.shadowFbo = shadowFbo;
    }

    /** Sets the MRT G-buffer framebuffer handle ({@code 0} renders into the host FBO). */
    public void setGbufferFbo(int gbufferFbo) {
        if (gbufferFbo < 0) {
            throw new IllegalArgumentException("gbufferFbo must be non-negative: " + gbufferFbo);
        }
        invalidateGbufferAttachmentCache();
        this.gbufferFbo = gbufferFbo;
    }

    /** Clears cached G-buffer FBO color/depth attachment probes so the next frame re-queries them. */
    public void invalidateGbufferAttachmentCache() {
        this.probedGbufferFboId = -1;
        this.probedGbufferDrawBuffers = null;
        this.probedGbufferHasColor = false;
        this.probedGbufferHasDepth = false;
        clearWarmHostSnapshots();
    }

    /** Returns a copy of the probed attached {@code GL_COLOR_ATTACHMENT*} list for {@code gbufferFbo}, or {@code null}. */
    public int[] getProbedGbufferDrawBuffers() {
        return copyDrawBuffers(this.probedGbufferDrawBuffers);
    }

    /**
     * Updates the MSFU {@code far} plane from the active render distance in blocks
     * (matching {@link HostAbi#HF_RENDER_DISTANCE}) when finite and greater than {@code near}.
     */
    public boolean setRenderDistanceBlocks(float renderDistanceBlocks) {
        return this.uniforms.setRenderDistanceBlocks(renderDistanceBlocks);
    }

    /** Syncs MSFU {@code far} from {@link HostAbi#HF_RENDER_DISTANCE} inside {@code hostFrame} when valid. */
    public boolean syncRenderDistanceFromHostFrame(OffHeapRegion hostFrame) {
        if (hostFrame == null || hostFrame.byteSize() < HostAbi.HF_RENDER_DISTANCE + 4L) {
            return false;
        }
        return this.uniforms.setRenderDistanceBlocks(hostFrame.getFloat(HostAbi.HF_RENDER_DISTANCE));
    }

    /** Returns the configured MRT G-buffer framebuffer handle ({@code 0} if unset). */
    public int getGbufferFbo() {
        return gbufferFbo;
    }

    /**
     * Enables or disables fast single-viewport host state save/restore for live Minecraft
     * adapters, skipping redundant per-frame {@code glGet*} and indexed {@code glIsEnabledi}
     * loops by restoring known vanilla scalar state. Defaults to {@code false} (strict query
     * save/restore).
     */
    public void setFastHostStateRestore(boolean enabled) {
        this.fastHostStateRestore = enabled;
    }

    /** Returns whether fast single-viewport host state save/restore is enabled. */
    public boolean isFastHostStateRestore() {
        return this.fastHostStateRestore;
    }

    /** Clears cached context-invariant GL limits (such as {@code GL_MAX_DRAW_BUFFERS}). */
    public void invalidateCachedGlLimits() {
        this.cachedMaxDrawBuffersGl = null;
        this.cachedMaxDrawBuffers = -1;
        clearWarmHostSnapshots();
    }

    private void clearWarmHostSnapshots() {
        this.hasWarmFrameSnapshot = false;
        this.hasWarmRenderLevelSnapshot = false;
        this.hasTrackedBoundFbo = false;
        clearTransientGlCache();
    }

    private void clearTransientGlCache() {
        this.trackedDrawBuffersFbo = -1;
        this.trackedDrawBuffers = null;
        this.hasTrackedViewport = false;
    }

    private void updateTrackedFbo(int target, int framebuffer) {
        if (target == GL_FRAMEBUFFER) {
            this.trackedDrawFbo = framebuffer;
            this.trackedReadFbo = framebuffer;
            this.hasTrackedBoundFbo = true;
            if (this.trackedDrawBuffersFbo != framebuffer) {
                this.trackedDrawBuffersFbo = -1;
                this.trackedDrawBuffers = null;
            }
        } else if (target == GL_DRAW_FRAMEBUFFER) {
            this.trackedDrawFbo = framebuffer;
            if (!this.hasTrackedBoundFbo) {
                this.trackedReadFbo = framebuffer;
                this.hasTrackedBoundFbo = true;
            }
            if (this.trackedDrawBuffersFbo != framebuffer) {
                this.trackedDrawBuffersFbo = -1;
                this.trackedDrawBuffers = null;
            }
        } else if (target == GL_READ_FRAMEBUFFER) {
            this.trackedReadFbo = framebuffer;
            if (!this.hasTrackedBoundFbo) {
                this.trackedDrawFbo = framebuffer;
                this.hasTrackedBoundFbo = true;
            }
        }
    }

    boolean hasTrackedBoundFbo() {
        return this.hasTrackedBoundFbo;
    }

    int getTrackedDrawFbo() {
        return this.trackedDrawFbo;
    }

    int getTrackedReadFbo() {
        return this.trackedReadFbo;
    }

    void noteTrackedFramebufferBind(int target, int framebuffer) {
        updateTrackedFbo(target, framebuffer);
    }

    float getSunPathRotationDeg() {
        return this.sunPathRotationDeg;
    }

    float getShadowDistance() {
        return this.shadowDistance;
    }

    float getShadowIntervalSize() {
        return this.shadowIntervalSize;
    }

    boolean sharesGl(GlCallbacks other) {
        return this.gl == other;
    }

    boolean isStageFboBound() {
        return this.stageFboBound;
    }

    int getTrackedCurrentProgram() {
        return this.currentProgram;
    }

    int getTrackedViewportWidth() {
        return this.viewportWidth;
    }

    int getTrackedViewportHeight() {
        return this.viewportHeight;
    }

    /** Sets the framebuffer owning the {@code depthtex1} pre-translucent depth attachment. */
    public void setDepthtex1Fbo(int depthtex1Fbo) {
        if (depthtex1Fbo < 0) {
            throw new IllegalArgumentException("depthtex1Fbo must be non-negative: " + depthtex1Fbo);
        }
        this.depthtex1Fbo = depthtex1Fbo;
    }

    /** Returns the explicitly configured {@code depthtex1} framebuffer handle ({@code 0} if unset). */
    public int getDepthtex1Fbo() {
        return depthtex1Fbo;
    }

    /**
     * Sets the {@code depthtex1} 2D depth texture handle used to lazily create and attach a
     * dedicated scratch framebuffer on the OpenGL thread when {@link #getDepthtex1Fbo()} is
     * {@code 0}.
     */
    public void setDepthtex1Texture(int depthtex1Tex) {
        if (depthtex1Tex < 0) {
            throw new IllegalArgumentException("depthtex1Tex must be non-negative: " + depthtex1Tex);
        }
        if (this.depthtex1Tex != depthtex1Tex) {
            this.depthtex1Tex = depthtex1Tex;
            this.depthScratchFboFailed = false;
        }
    }

    /** Returns the configured {@code depthtex1} texture handle ({@code 0} if unset). */
    public int getDepthtex1Texture() {
        return depthtex1Tex;
    }

    /** Returns the lazily allocated scratch framebuffer handle for {@code depthtex1}, or {@code 0}. */
    public int getOwnedDepthScratchFbo() {
        return ownedDepthScratchFbo;
    }

    /** Returns the lazily allocated neutral 1x1 {@code normals} fallback texture handle, or {@code 0}. */
    public int getOwnedDefaultNormalTex() {
        return ownedDefaultNormalTex;
    }

    /** Returns the lazily allocated neutral 1x1 {@code specular} fallback texture handle, or {@code 0}. */
    public int getOwnedDefaultSpecularTex() {
        return ownedDefaultSpecularTex;
    }

    /** Returns the lazily allocated lower-horizon sky void VAO handle, or {@code 0}. */
    public int getOwnedSkyVoidVao() {
        return ownedSkyVoidVao;
    }

    /** Returns the lazily allocated lower-horizon sky void VBO handle, or {@code 0}. */
    public int getOwnedSkyVoidVbo() {
        return ownedSkyVoidVbo;
    }

    /**
     * Deletes any OpenGL resources owned lazily by this bridge (such as the scratch
     * {@code depthtex1} snapshot framebuffer, neutral 1x1 PBR fallback textures, and
     * the lower-horizon sky void mesh). Safe to invoke repeatedly and during shutdown.
     */
    public void releaseGlResources() {
        int scratch = ownedDepthScratchFbo;
        ownedDepthScratchFbo = 0;
        ownedDepthScratchAttachedTex = 0;
        depthScratchFboFailed = false;
        int normalTex = ownedDefaultNormalTex;
        int specularTex = ownedDefaultSpecularTex;
        GlCallbacks pbrGl = ownedDefaultPbrTexGl;
        ownedDefaultNormalTex = 0;
        ownedDefaultSpecularTex = 0;
        ownedDefaultPbrTexGl = null;
        defaultPbrTexFailed = false;
        int skyVao = ownedSkyVoidVao;
        int skyVbo = ownedSkyVoidVbo;
        GlCallbacks skyGl = ownedSkyVoidGl;
        ownedSkyVoidVao = 0;
        ownedSkyVoidVbo = 0;
        ownedSkyVoidGl = null;
        skyVoidMeshFailed = false;
        skyVoidDrawnThisFrame = false;
        invalidateUniformLocationCache();
        this.pendingTextureDimInvalidation.getAndSet(false);
        clearTextureDimensionCacheArrays();
        if (scratch > 0 || normalTex > 0 || specularTex > 0 || skyVao > 0 || skyVbo > 0) {
            bypassDepth++;
            try {
                if (scratch > 0) {
                    try {
                        gl.deleteFramebuffer(scratch);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "GBUFFER_SCRATCH_FBO_DELETE_FAILED",
                                "deleteFramebuffer(" + scratch + ") failed: " + t);
                    }
                }
                GlCallbacks texTarget = pbrGl != null ? pbrGl : gl;
                safeDeleteTexture(texTarget, normalTex);
                safeDeleteTexture(texTarget, specularTex);
                GlCallbacks meshTarget = skyGl != null ? skyGl : gl;
                safeDeleteSkyVoidMesh(meshTarget, skyVao, skyVbo);
            } finally {
                bypassDepth--;
            }
        }
    }

    /** Sets the shadow pass framebuffer handle ({@code 0} disables shadow binding). */
    public void setShadowFbo(int shadowFbo) {
        if (shadowFbo < 0) {
            throw new IllegalArgumentException("shadowFbo must be non-negative: " + shadowFbo);
        }
        this.shadowFbo = shadowFbo;
    }

    /** Returns the configured shadow pass framebuffer handle ({@code 0} if unset). */
    public int getShadowFbo() {
        return shadowFbo;
    }

    /** Sets the square shadow map resolution in texels (typically 1024, 2048, or 4096). */
    public void setShadowResolution(int shadowResolution) {
        if (shadowResolution <= 0 || shadowResolution > MAX_SHADOW_RESOLUTION) {
            throw new IllegalArgumentException(
                    "shadowResolution must be in [1, " + MAX_SHADOW_RESOLUTION + "]: " + shadowResolution);
        }
        this.shadowResolution = shadowResolution;
    }

    /** Returns the configured shadow map resolution in texels. */
    public int getShadowResolution() {
        return shadowResolution;
    }

    /** Configures shadow projection parameters used by {@link #beginShadowPass()}. */
    public void configureShadow(float sunPathRotationDeg, float shadowDistance, float shadowIntervalSize) {
        this.sunPathRotationDeg = Float.isFinite(sunPathRotationDeg) ? sunPathRotationDeg : 0.0f;
        this.shadowDistance = (Float.isFinite(shadowDistance) && shadowDistance > 0.0f)
                ? shadowDistance
                : DEFAULT_SHADOW_DISTANCE;
        this.shadowIntervalSize = (Float.isFinite(shadowIntervalSize) && shadowIntervalSize >= 0.0f)
                ? shadowIntervalSize
                : DEFAULT_SHADOW_INTERVAL_SIZE;
    }

    /** Controls whether {@link #beginShadowPass()} recomputes shadow matrices automatically. */
    public void setAutoComputeShadowMatrices(boolean autoCompute) {
        this.autoComputeShadowMatrices = autoCompute;
    }

    /** Sets the fallback viewport dimensions used when {@link GlCallbacks#getViewport(int[])} returns {@code false}. */
    public void setViewportSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Viewport dimensions must be positive: " + width + "x" + height);
        }
        if (this.viewportWidth != width || this.viewportHeight != height) {
            clearWarmHostSnapshots();
        }
        this.viewportWidth = width;
        this.viewportHeight = height;
        this.uniforms.setViewport(width, height);
    }

    /** Assigns an OpenGL program ID ({@code 0} clears) to a canonical {@code STAGE_*}. */
    public void setStageProgram(int stage, int programId) {
        if (!isValidStage(stage)) {
            throw new IllegalArgumentException("Invalid stage ID: " + stage);
        }
        if (programId < 0) {
            throw new IllegalArgumentException("programId must be non-negative: " + programId);
        }
        if (this.stagePrograms[stage] != programId) {
            this.stagePrograms[stage] = programId;
            invalidateUniformLocationCache();
        }
    }

    /**
     * Replaces the entire stage-to-program table (or clears all entries when {@code null}),
     * marking the table as sparse so unset entries walk {@link #fallbackParent(int)}.
     */
    public void setStagePrograms(int[] programs) {
        setStagePrograms(programs, false);
    }

    /**
     * Replaces the entire stage-to-program table (or clears all entries when {@code null}).
     * When {@code fullyResolved} is {@code true}, {@code 0} entries skip
     * {@link #fallbackParent(int)} traversal during stage and framebuffer resolution.
     */
    public void setStagePrograms(int[] programs, boolean fullyResolved) {
        if (programs == null) {
            clearStagePrograms();
            return;
        }
        int limit = Math.min(programs.length, STAGE_TABLE_SIZE);
        for (int i = 1; i < limit; i++) {
            int p = programs[i];
            if (p < 0) {
                throw new IllegalArgumentException("programId at stage " + i + " must be non-negative: " + p);
            }
        }
        boolean hadAnyProgram = false;
        boolean changed = false;
        for (int i = 0; i < STAGE_TABLE_SIZE; i++) {
            int prev = this.stagePrograms[i];
            if (prev > 0) {
                hadAnyProgram = true;
            }
            int next = (i < limit && isValidStage(i)) ? programs[i] : 0;
            if (prev != next) {
                this.stagePrograms[i] = next;
                changed = true;
            }
        }
        this.stageProgramsFullyResolved = fullyResolved;
        invalidateGbufferAttachmentCache();
        if (changed) {
            if (hadAnyProgram) {
                resetCrossPackState();
            } else {
                invalidateUniformLocationCache();
            }
        }
    }

    /**
     * Controls whether the current stage-to-program table is already fully resolved
     * so {@code 0} entries do not walk {@link #fallbackParent(int)}.
     */
    public void setStageProgramsFullyResolved(boolean fullyResolved) {
        this.stageProgramsFullyResolved = fullyResolved;
    }

    /**
     * Returns {@code true} when the current stage-to-program table is treated as
     * fully resolved and {@code 0} entries skip {@link #fallbackParent(int)}.
     */
    public boolean isStageProgramsFullyResolved() {
        return this.stageProgramsFullyResolved;
    }

    /** Clears all registered stage programs, resets pack state, and invalidates cached uniforms. */
    public void clearStagePrograms() {
        Arrays.fill(this.stagePrograms, 0);
        this.stageProgramsFullyResolved = false;
        resetCrossPackState();
    }

    /**
     * Clears all 64 shader-program uniform location and last-uploaded value slots
     * (stage and draw-scoped pack caches) and marks all draw uniforms dirty
     * ({@code DIRTY_ALL}). Call when OpenGL may reuse integer program IDs across
     * shaderpack switches or reloads.
     */
    public void invalidateProgramUniformCache() {
        Arrays.fill(this.cachedProgId, 0);
        Arrays.fill(this.cachedLocTexMatrix, -1);
        Arrays.fill(this.cachedLocChunkOffset, -1);
        Arrays.fill(this.cachedLocAlphaTestRef, -1);
        Arrays.fill(this.cachedLocEntityColor, -1);
        Arrays.fill(this.cachedLocEntityId, -1);
        Arrays.fill(this.cachedLocRenderStage, -1);
        Arrays.fill(this.cachedLastRenderStage, -1);
        Arrays.fill(this.cachedLocNormals, -1);
        Arrays.fill(this.cachedLocSpecular, -1);
        Arrays.fill(this.cachedLocAtlasSize, -1);
        Arrays.fill(this.cachedDrawProgId, 0);
        this.lastUploadedAtlasProg = 0;
        this.lastUploadedAtlasW = 0;
        this.lastUploadedAtlasH = 0;
        this.drawUniformUploadedProgram = 0;
        this.uniformsReappliedProgram = 0;
        this.drawUniformDirtyMask = DIRTY_ALL;
    }

    /**
     * Marks the 64-slot texture-dimension cache (used for {@code atlasSize}) for clearing on the
     * render thread before the next lookup or frame. Issues no GL calls and is safe to invoke
     * from any thread (for example at the end of a vanilla resource reload).
     */
    public void invalidateTextureDimensionCache() {
        this.pendingTextureDimInvalidation.set(true);
    }

    private void flushPendingTextureDimInvalidation() {
        if (this.pendingTextureDimInvalidation.get() && this.pendingTextureDimInvalidation.getAndSet(false)) {
            clearTextureDimensionCacheArrays();
        }
    }

    private void clearTextureDimensionCacheArrays() {
        Arrays.fill(this.cachedTexDimId, 0);
        Arrays.fill(this.cachedTexDimW, 0);
        Arrays.fill(this.cachedTexDimH, 0);
        this.lastUploadedAtlasProg = 0;
        this.lastUploadedAtlasW = 0;
        this.lastUploadedAtlasH = 0;
    }

    /**
     * Clears cached pack and vanilla uniform locations so subsequent stage binds
     * re-query them via {@link GlCallbacks#getUniformLocation(int, String)} (for
     * example after re-linking a shaderpack that reuses OpenGL program names).
     */
    public void invalidateUniformLocationCache() {
        invalidateProgramUniformCache();
        Arrays.fill(this.cachedVanillaProgId, 0);
    }

    /**
     * Clears cached G-buffer FBO attachment probes, program uniform locations, and
     * texture dimensions so recycled OpenGL names are re-queried on next use.
     */
    public void invalidateAllPackCaches() {
        invalidateGbufferAttachmentCache();
        invalidateUniformLocationCache();
        this.pendingTextureDimInvalidation.getAndSet(false);
        clearTextureDimensionCacheArrays();
    }

    private void clearDisabledPackState() {
        Arrays.fill(this.stageAlphaTestRef, Float.NaN);
        this.entityId = -1;
        this.packWaterEntityId = 0;
        Arrays.fill(this.uniforms.entityColor, 0.0f);
        this.renderStageOverride = -1;
        this.layerRenderStage = -1;
        this.skyVoidDrawnThisFrame = false;
        resetChunkOffset();
        resetCapturedVanillaUniforms();
        invalidateAllPackCaches();
    }

    private void resetCrossPackState() {
        clearDisabledPackState();
        synchronized (lifecycleLock) {
            int prevActive = this.activeStageProgram;
            if (prevActive > 0 && this.currentProgram == prevActive) {
                // Mark the bound GL program unknown without issuing a GL call so the owning
                // render thread still restores savedStageProgram during endStage() cleanup
                // and re-binds on any subsequent stage reusing the same integer program ID.
                this.currentProgram = -1;
            }
            this.activeStageProgram = 0;
            this.activeStageFbo = 0;
            this.activeStageResolved = STAGE_NONE;
            this.stageFboBound = false;
            this.interceptActive = false;
        }
    }

    /**
     * Sets an optional per-stage {@code alphaTestRef} override for a canonical
     * stage. Passing a negative or non-finite value (such as {@link Float#NaN})
     * clears the override so {@link ShaderFrameUniforms#alphaTestRef} is used.
     */
    public void setStageAlphaTestRef(int stage, float ref) {
        if (!isValidStage(stage)) {
            throw new IllegalArgumentException("Invalid stage ID: " + stage);
        }
        float next = (Float.isFinite(ref) && ref >= 0.0f) ? ref : Float.NaN;
        if (Float.floatToRawIntBits(this.stageAlphaTestRef[stage]) != Float.floatToRawIntBits(next)) {
            this.stageAlphaTestRef[stage] = next;
            if (this.currentStage == stage || this.activeStageResolved == stage) {
                this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
                uploadActiveAlphaTestRefIfBound();
            }
        }
    }

    /** Returns the per-stage {@code alphaTestRef} override, or {@link Float#NaN} when unset. */
    public float getStageAlphaTestRef(int stage) {
        if (!isValidStage(stage)) {
            throw new IllegalArgumentException("Invalid stage ID: " + stage);
        }
        return this.stageAlphaTestRef[stage];
    }

    /**
     * Replaces all per-stage {@code alphaTestRef} overrides (or clears all when {@code null}).
     * Negative, non-finite, or missing entries clear that stage's override to {@link Float#NaN}.
     */
    public void setStageAlphaTestRefs(float[] refs) {
        if (refs == null) {
            clearStageAlphaTestRefs();
            return;
        }
        boolean activeChanged = false;
        for (int i = 1; i < STAGE_TABLE_SIZE; i++) {
            float raw = (i < refs.length && isValidStage(i)) ? refs[i] : Float.NaN;
            float next = (Float.isFinite(raw) && raw >= 0.0f) ? raw : Float.NaN;
            if (Float.floatToRawIntBits(this.stageAlphaTestRef[i]) != Float.floatToRawIntBits(next)) {
                this.stageAlphaTestRef[i] = next;
                if (this.currentStage == i || this.activeStageResolved == i) {
                    activeChanged = true;
                }
            }
        }
        if (activeChanged) {
            this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
            uploadActiveAlphaTestRefIfBound();
        }
    }

    /** Clears all per-stage {@code alphaTestRef} overrides back to {@link Float#NaN}. */
    public void clearStageAlphaTestRefs() {
        boolean activeChanged = false;
        int nanBits = Float.floatToRawIntBits(Float.NaN);
        for (int i = 1; i < STAGE_TABLE_SIZE; i++) {
            if (Float.floatToRawIntBits(this.stageAlphaTestRef[i]) != nanBits) {
                this.stageAlphaTestRef[i] = Float.NaN;
                if (this.currentStage == i || this.activeStageResolved == i) {
                    activeChanged = true;
                }
            }
        }
        if (activeChanged) {
            this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
            uploadActiveAlphaTestRefIfBound();
        }
    }

    private void uploadActiveAlphaTestRefIfBound() {
        if (enabled && activeStageProgram > 0 && currentProgram == activeStageProgram
                && isValidStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                int slot = resolveUniformCacheSlot(currentProgram);
                int loc = cachedLocAlphaTestRef[slot];
                if (loc >= 0) {
                    gl.uniform1f(loc, resolveAlphaTestRef(currentStage, activeStageResolved));
                }
            } finally {
                bypassDepth--;
            }
        }
    }

    /**
     * Sets one column-major 4x4 entry ({@code 0..7}) of {@code marrow_TextureMatrix[8]}
     * and uploads it immediately when a {@code gbuffers_*} stage program is bound.
     */
    public void setTextureMatrix(int slot, float[] mat16) {
        if (slot < 0 || slot >= TEXTURE_MATRIX_COUNT) {
            throw new IllegalArgumentException("texture matrix slot out of range [0..7]: " + slot);
        }
        validateMatrix(mat16, "mat16");
        System.arraycopy(mat16, 0, this.textureMatrices, slot * 16, 16);
        if (slot == 0) {
            this.hasCapturedTexMat = false;
        }
        this.drawUniformDirtyMask |= DIRTY_TEXMAT;
        uploadTextureMatricesIfActive();
    }

    /** Copies one column-major 4x4 entry ({@code 0..7}) of {@code marrow_TextureMatrix[8]} into {@code out16}. */
    public void getTextureMatrix(int slot, float[] out16) {
        if (slot < 0 || slot >= TEXTURE_MATRIX_COUNT) {
            throw new IllegalArgumentException("texture matrix slot out of range [0..7]: " + slot);
        }
        validateMatrix(out16, "out16");
        System.arraycopy(this.textureMatrices, slot * 16, out16, 0, 16);
    }

    /**
     * Resets {@code marrow_TextureMatrix[8]} to canonical defaults (slot 0 identity,
     * slot 1 vanilla lightmap matrix via {@link #computeVanillaLightmapTextureMatrix},
     * slots 2..7 identity) and uploads when a {@code gbuffers_*} program is active.
     */
    public void resetTextureMatrices() {
        for (int i = 0; i < TEXTURE_MATRIX_COUNT; i++) {
            if (i == 1) {
                computeVanillaLightmapTextureMatrix(this.textureMatrices, 16);
            } else {
                setIdentity4x4At(this.textureMatrices, i * 16);
            }
        }
        this.hasCapturedTexMat = false;
        this.drawUniformDirtyMask |= DIRTY_TEXMAT;
        uploadTextureMatricesIfActive();
    }

    private void resetChunkOffset() {
        this.chunkOffset[0] = 0.0f;
        this.chunkOffset[1] = 0.0f;
        this.chunkOffset[2] = 0.0f;
        this.hasCapturedChunkOffset = false;
        this.drawUniformDirtyMask |= DIRTY_CHUNK;
    }

    private void uploadChunkOffsetIfPresent(int program) {
        if (program <= 0) {
            return;
        }
        int slot = resolveUniformCacheSlot(program);
        int loc = cachedLocChunkOffset[slot];
        if (loc >= 0) {
            gl.uniform3f(loc, this.chunkOffset[0], this.chunkOffset[1], this.chunkOffset[2]);
        }
    }

    /**
     * Updates the per-chunk {@code chunkOffset} ({@code vec3}) uniform and uploads
     * it immediately when a stage program (gbuffer or shadow) is active.
     */
    public void setChunkOffset(float x, float y, float z) {
        float sx = sanitizeFinite(x);
        float sy = sanitizeFinite(y);
        float sz = sanitizeFinite(z);
        this.chunkOffset[0] = sx;
        this.chunkOffset[1] = sy;
        this.chunkOffset[2] = sz;
        this.hasCapturedChunkOffset = false;
        this.drawUniformDirtyMask |= DIRTY_CHUNK;
        if (enabled && currentProgram > 0 && isValidStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                int slot = resolveUniformCacheSlot(currentProgram);
                int loc = cachedLocChunkOffset[slot];
                if (loc >= 0) {
                    gl.uniform3f(loc, sx, sy, sz);
                }
            } finally {
                bypassDepth--;
            }
        }
    }

    /** Copies the current {@code chunkOffset} {@code [x, y, z]} into {@code out3}. */
    public void getChunkOffset(float[] out3) {
        if (out3 == null || out3.length < 3) {
            throw new IllegalArgumentException("out3 must have length >= 3");
        }
        out3[0] = this.chunkOffset[0];
        out3[1] = this.chunkOffset[1];
        out3[2] = this.chunkOffset[2];
    }

    /**
     * Updates {@link ShaderFrameUniforms#alphaTestRef} and uploads it via
     * {@link GlCallbacks#uniform1f(int, float)} when a stage program (gbuffer or
     * shadow) is active.
     */
    public void setAlphaTestRef(float ref) {
        float safe = sanitizeFinite(ref);
        this.uniforms.alphaTestRef = safe;
        this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
        uploadActiveAlphaTestRefIfBound();
    }

    /** Returns the current {@link ShaderFrameUniforms#alphaTestRef}. */
    public float getAlphaTestRef() {
        return this.uniforms.alphaTestRef;
    }

    /**
     * Updates {@link ShaderFrameUniforms#entityColor} (hurt/overlay RGBA tint)
     * and uploads it immediately when a {@code gbuffers_*} stage program is active.
     */
    public void setEntityColor(float r, float g, float b, float a) {
        float sr = sanitizeFinite(r);
        float sg = sanitizeFinite(g);
        float sb = sanitizeFinite(b);
        float sa = sanitizeFinite(a);
        this.uniforms.entityColor[0] = sr;
        this.uniforms.entityColor[1] = sg;
        this.uniforms.entityColor[2] = sb;
        this.uniforms.entityColor[3] = sa;
        this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
        if (enabled && currentProgram > 0 && isGbufferStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                int slot = resolveUniformCacheSlot(currentProgram);
                int loc = cachedLocEntityColor[slot];
                if (loc >= 0) {
                    gl.uniform4f(loc, sr, sg, sb, sa);
                }
            } finally {
                bypassDepth--;
            }
        }
    }

    /**
     * Updates the active per-draw {@code entityId} ({@code -1} when none) and
     * uploads it immediately when a {@code gbuffers_*} stage program is active.
     */
    public void setEntityId(int entityId) {
        this.entityId = entityId;
        this.drawUniformDirtyMask |= DIRTY_STAGE_SCALARS;
        if (enabled && currentProgram > 0 && isGbufferStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                int slot = resolveUniformCacheSlot(currentProgram);
                int loc = cachedLocEntityId[slot];
                if (loc >= 0) {
                    gl.uniform1i(loc, entityId);
                }
            } finally {
                bypassDepth--;
            }
        }
    }

    /** Returns the active per-draw {@code entityId} ({@code -1} when unset). */
    public int getEntityId() {
        return this.entityId;
    }

    /**
     * Sets the active shaderpack's unsigned 16-bit {@code mc_Entity} ID used as the
     * generic vertex attribute fallback at {@link #ATTR_LOC_MC_ENTITY} during water stages.
     * Negative values clamp to {@code 0}; values are masked to {@code 0..65535}.
     */
    public void setPackWaterEntityId(int entityId) {
        this.packWaterEntityId = entityId > 0 ? (entityId & 0xFFFF) : 0;
    }

    /** Returns the active shaderpack's unsigned 16-bit water {@code mc_Entity} ID ({@code 0} when unset). */
    public int getPackWaterEntityId() {
        return this.packWaterEntityId;
    }

    /**
     * Sets a fine-grained {@code MC_RENDER_STAGE_*} override ({@code 0..23}) for
     * sub-draws within a stage (for example {@link #MC_RENDER_STAGE_VOID},
     * {@link #MC_RENDER_STAGE_STARS}, {@link #MC_RENDER_STAGE_SUN}, or
     * {@link #MC_RENDER_STAGE_MOON}). Pass {@code -1} to clear the override and
     * revert to {@link #defaultRenderStageForGbufferStage(int)}.
     *
     * <p>Uploads immediately (dirty-checked, zero extra uniform lookups) when a
     * pack stage program is actively bound; in draw-scoped mode, defers the upload
     * until {@link #onBeforeDraw()}.
     */
    public void setRenderStageOverride(int mcRenderStage) {
        if (mcRenderStage < -1 || mcRenderStage > MAX_MC_RENDER_STAGE) {
            throw new IllegalArgumentException(
                    "renderStage out of range [-1.." + MAX_MC_RENDER_STAGE + "]: " + mcRenderStage);
        }
        if (this.renderStageOverride == mcRenderStage) {
            return;
        }
        this.renderStageOverride = mcRenderStage;
        this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
        if (enabled && activeStageProgram > 0 && currentProgram == activeStageProgram
                && isValidStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                uploadRenderStageIfDirty(currentProgram, currentStage);
            } finally {
                bypassDepth--;
            }
        }
    }

    /**
     * Clears any active {@code MC_RENDER_STAGE_*} override (resetting it to {@code -1})
     * so {@link #defaultRenderStageForGbufferStage(int)} is used again.
     */
    public void clearRenderStageOverride() {
        setRenderStageOverride(-1);
    }

    /** Returns the active {@code MC_RENDER_STAGE_*} override, or {@code -1} when unset. */
    public int getRenderStageOverride() {
        return this.renderStageOverride;
    }

    /**
     * Sets a layer-derived {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23}) for the current or
     * upcoming stage, or {@code -1} to clear it and fall back to
     * {@link #defaultRenderStageForGbufferStage(int)}. Any explicit override set via
     * {@link #setRenderStageOverride(int)} takes precedence over the layer render stage.
     */
    public void setLayerRenderStage(int mcRenderStage) {
        if (mcRenderStage < -1 || mcRenderStage > MAX_MC_RENDER_STAGE) {
            throw new IllegalArgumentException(
                    "layerRenderStage out of range [-1.." + MAX_MC_RENDER_STAGE + "]: " + mcRenderStage);
        }
        if (this.layerRenderStage == mcRenderStage) {
            return;
        }
        this.layerRenderStage = mcRenderStage;
        if (this.renderStageOverride >= 0) {
            return;
        }
        this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
        if (enabled && activeStageProgram > 0 && currentProgram == activeStageProgram
                && isValidStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                uploadRenderStageIfDirty(currentProgram, currentStage);
            } finally {
                bypassDepth--;
            }
        }
    }

    /** Returns the active layer-derived {@code MC_RENDER_STAGE_*} ordinal, or {@code -1} when unset. */
    public int getLayerRenderStage() {
        return this.layerRenderStage;
    }

    /**
     * Returns the effective {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23}) that
     * applies to the current stage (explicit override when non-negative, then
     * layer render stage when non-negative, otherwise the default mapping from
     * {@link #defaultRenderStageForGbufferStage(int)}).
     */
    public int getEffectiveRenderStage() {
        return resolveRenderStage(this.currentStage);
    }

    private int resolveRenderStage(int stage) {
        if (this.renderStageOverride >= 0) {
            return this.renderStageOverride;
        }
        if (this.layerRenderStage >= 0) {
            return this.layerRenderStage;
        }
        return defaultRenderStageForGbufferStage(stage);
    }

    private void resetRenderStageOverride() {
        if (this.renderStageOverride != -1) {
            this.renderStageOverride = -1;
            this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
        }
    }

    private void resetLayerRenderStage() {
        if (this.layerRenderStage != -1) {
            this.layerRenderStage = -1;
            if (this.renderStageOverride < 0) {
                this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
            }
        }
    }

    private void resetRenderStages() {
        resetRenderStageOverride();
        resetLayerRenderStage();
    }

    private void uploadRenderStageIfDirty(int program, int stage) {
        if (program <= 0) {
            return;
        }
        int slot = resolveUniformCacheSlot(program);
        uploadRenderStageForSlotIfDirty(slot, stage);
    }

    private void uploadRenderStageForSlotIfDirty(int slot, int stage) {
        int loc = this.cachedLocRenderStage[slot];
        if (loc < 0) {
            return;
        }
        int value = resolveRenderStage(stage);
        if (this.cachedLastRenderStage[slot] == value) {
            return;
        }
        gl.uniform1i(loc, value);
        this.cachedLastRenderStage[slot] = value;
    }

    /** Resolves the effective program ID for {@code stage} using the current stage table. */
    public int getResolvedProgramId(int stage) {
        int resolved = resolveStageId(stage);
        return resolved > STAGE_NONE ? this.stagePrograms[resolved] : 0;
    }

    /**
     * Assigns an optional per-stage framebuffer handle ({@code 0} clears) for {@code stage}.
     * When set, {@link #beginStage(int)} binds this FBO (carrying the pass's exact
     * {@code RENDERTARGETS}/{@code DRAWBUFFERS} attachments) instead of the shared {@code gbufferFbo}.
     */
    public void setStageFbo(int stage, int fbo) {
        if (!isValidStage(stage)) {
            throw new IllegalArgumentException("Invalid stage ID: " + stage);
        }
        if (fbo < 0) {
            throw new IllegalArgumentException("stage fbo must be non-negative: " + fbo);
        }
        this.stageFbos[stage] = fbo;
    }

    /** Replaces the entire per-stage FBO table ({@code null} clears all entries). */
    public void setStageFbos(int[] fbos) {
        if (fbos == null) {
            clearStageFbos();
            return;
        }
        int limit = Math.min(fbos.length, STAGE_TABLE_SIZE);
        for (int i = 1; i < limit; i++) {
            if (fbos[i] < 0) {
                throw new IllegalArgumentException("stage fbo at " + i + " must be non-negative: " + fbos[i]);
            }
        }
        boolean changed = false;
        for (int i = 0; i < STAGE_TABLE_SIZE; i++) {
            int next = (i < limit && isValidStage(i)) ? fbos[i] : 0;
            if (this.stageFbos[i] != next) {
                this.stageFbos[i] = next;
                changed = true;
            }
        }
        if (changed) {
            onStageFbosChanged();
        }
    }

    /** Clears all per-stage FBO overrides so stages fall back to {@code gbufferFbo}/{@code shadowFbo}. */
    public void clearStageFbos() {
        Arrays.fill(this.stageFbos, 0);
        onStageFbosChanged();
    }

    private void onStageFbosChanged() {
        invalidateGbufferAttachmentCache();
        synchronized (lifecycleLock) {
            if (!inShadowPass) {
                this.activeStageFbo = 0;
                this.stageFboBound = false;
                this.interceptActive = enabled && !pendingDisableRestore && this.activeStageProgram > 0;
            }
        }
    }

    /** Returns the raw per-stage FBO override for {@code stage}, or {@code 0} when unset. */
    public int getStageFbo(int stage) {
        if (!isValidStage(stage)) {
            return 0;
        }
        return this.stageFbos[stage];
    }

    /**
     * Resolves the effective framebuffer for {@code stage}. When
     * {@link #isStageProgramsFullyResolved()} is {@code true}, returns {@code 0} directly
     * whenever {@code stagePrograms[stage] <= 0} without walking {@link #fallbackParent(int)},
     * and otherwise returns {@code stageFbos[stage]} or {@code shadowFbo}/{@code gbufferFbo}.
     * In sparse mode, checks {@code stageFbos[stage]}, the resolved program stage, the
     * OptiFine fallback parent chain, and finally {@code shadowFbo} or {@code gbufferFbo}.
     */
    public int resolveStageFbo(int stage) {
        if (isValidStage(stage)) {
            if (this.stageProgramsFullyResolved) {
                if (this.stagePrograms[stage] <= 0) {
                    return 0;
                }
                int direct = this.stageFbos[stage];
                if (direct > 0) {
                    return direct;
                }
                return isShadowStage(stage) ? this.shadowFbo : this.gbufferFbo;
            }
            int direct = this.stageFbos[stage];
            if (direct > 0) {
                return direct;
            }
            int resolved = resolveStageId(stage, this.stagePrograms);
            if (resolved > STAGE_NONE && this.stageFbos[resolved] > 0) {
                return this.stageFbos[resolved];
            }
            int cur = fallbackParent(stage);
            int guard = 0;
            while (cur > STAGE_NONE && guard < STAGE_TABLE_SIZE) {
                if (this.stageFbos[cur] > 0) {
                    return this.stageFbos[cur];
                }
                cur = fallbackParent(cur);
                guard++;
            }
            return isShadowStage(stage) ? this.shadowFbo : this.gbufferFbo;
        }
        return this.gbufferFbo;
    }

    /** Returns {@code true} while main-FBO redirection is held across {@code LevelRenderer.renderLevel}. */
    public boolean isRenderLevelFboLocked() {
        return renderLevelFboLocked;
    }

    /**
     * Locks main-FBO redirection to {@code gbufferFbo} across {@code LevelRenderer.renderLevel}
     * so intermediate {@code mainRenderTarget.bindWrite} calls between terrain/sky/water stages
     * (such as entity, particle, and hand rendering) do not escape back to the vanilla main FBO.
     */
    public void beginRenderLevel() {
        if (!enabled || gbufferFbo <= 0 || inShadowPass || renderLevelFboLocked || renderLevelFboLockPending) {
            return;
        }
        bypassDepth++;
        try {
            final boolean fast = this.fastHostStateRestore;
            int curDraw;
            int curRead;
            if (fast && this.inFrame && !isEffectiveDrawScopedSwap() && this.gbufferFbo > 0) {
                curDraw = this.gbufferFbo;
                curRead = this.gbufferFbo;
            } else if (fast && this.hasWarmRenderLevelSnapshot) {
                curDraw = this.warmRenderLevelDrawFbo;
                curRead = this.warmRenderLevelReadFbo;
            } else {
                curDraw = gl.getBoundFramebuffer();
                curRead = gl.getBoundReadFramebuffer();
                this.warmRenderLevelDrawFbo = curDraw;
                this.warmRenderLevelReadFbo = curRead;
                this.hasWarmRenderLevelSnapshot = true;
            }
            this.trackedDrawFbo = curDraw;
            this.trackedReadFbo = curRead;
            this.hasTrackedBoundFbo = true;
            renderLevelSavedDrawFbo = curDraw;
            renderLevelSavedReadFbo = curRead;
            hasRenderLevelSavedFbo = true;
            renderLevelFboBoundByLock = false;
            if (curDraw != gbufferFbo && curDraw != 0) {
                capturedMainFbo = curDraw;
            } else if (curDraw == 0 && capturedMainFbo == 0) {
                capturedMainFbo = 0;
            }
            activeGbufferFbo = gbufferFbo;
            if (!gbufferClearedThisFrame) {
                boolean boundForClear = curDraw != gbufferFbo || curRead != gbufferFbo;
                Throwable clearErr = null;
                try {
                    if (boundForClear) {
                        bindFramebufferInternal(GL_FRAMEBUFFER, gbufferFbo);
                    }
                    clearGbufferAttachmentsInBeginFrame(viewportWidth, viewportHeight);
                    if (defaultDrawBuffers != null) {
                        drawBuffersInternal(defaultDrawBuffers);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        hasRenderLevelSavedFbo = false;
                        renderLevelSavedDrawFbo = 0;
                        renderLevelSavedReadFbo = 0;
                        throw (VirtualMachineError) t;
                    }
                    clearErr = t;
                }
                if (boundForClear) {
                    clearErr = restoreReadDrawFramebuffers(
                            "beginRenderLevel.clearRestore", curRead, curDraw, clearErr);
                }
                if (clearErr != null) {
                    hasRenderLevelSavedFbo = false;
                    renderLevelSavedDrawFbo = 0;
                    renderLevelSavedReadFbo = 0;
                    stageFboBound = false;
                    rethrowIfPresent(clearErr);
                }
            }
            // Defer binding and locking gbufferFbo until the first non-shadow stage so vanilla's
            // initial fog-color clear in LevelRenderer.renderLevel does not overwrite zero-cleared
            // auxiliary G-buffer color attachments before sky or terrain rendering starts.
            boolean armed;
            synchronized (lifecycleLock) {
                armed = enabled && !pendingDisableRestore;
                renderLevelFboLockPending = armed;
                if (armed && !inFrame && frameThread == null) {
                    frameThread = Thread.currentThread();
                }
            }
            if (!armed) {
                hasRenderLevelSavedFbo = false;
                renderLevelSavedDrawFbo = 0;
                renderLevelSavedReadFbo = 0;
                stageFboBound = false;
                BridgeHook.setRenderLevelLockState(this, false, false);
                return;
            }
            stageFboBound = (curDraw == gbufferFbo);
            BridgeHook.attachAndSetRenderLevelPending(this);
        } finally {
            bypassDepth--;
        }
    }

    /**
     * Releases the {@code LevelRenderer.renderLevel} FBO lock and restores the saved vanilla main
     * framebuffer strictly before {@code onWorldPost} composites into it.
     */
    public void endRenderLevel() {
        boolean shouldRestore;
        boolean detachNow = false;
        synchronized (lifecycleLock) {
            if (!renderLevelFboLockPending && !renderLevelFboLocked && !hasRenderLevelSavedFbo) {
                return;
            }
            shouldRestore = hasRenderLevelSavedFbo && (renderLevelFboLocked || renderLevelFboBoundByLock);
            renderLevelFboLockPending = false;
            renderLevelFboLocked = false;
            if (!inFrame && !inShadowPass && currentStage == STAGE_NONE) {
                frameThread = null;
                pendingDisableRestore = false;
                detachNow = !enabled;
                if (detachNow) {
                    clearDisabledPackState();
                }
            }
        }
        Throwable firstError = null;
        if (shouldRestore) {
            bypassDepth++;
            try {
                firstError = restoreReadDrawFramebuffers(
                        "endRenderLevel", renderLevelSavedReadFbo, renderLevelSavedDrawFbo, firstError);
            } finally {
                hasRenderLevelSavedFbo = false;
                renderLevelFboBoundByLock = false;
                renderLevelSavedDrawFbo = 0;
                renderLevelSavedReadFbo = 0;
                stageFboBound = false;
                if (!inFrame) {
                    this.hasTrackedBoundFbo = false;
                }
                clearTransientGlCache();
                bypassDepth--;
                BridgeHook.setRenderLevelLockState(this, false, false);
            }
        } else {
            hasRenderLevelSavedFbo = false;
            renderLevelFboBoundByLock = false;
            renderLevelSavedDrawFbo = 0;
            renderLevelSavedReadFbo = 0;
            if (!inFrame) {
                this.hasTrackedBoundFbo = false;
            }
            clearTransientGlCache();
            BridgeHook.setRenderLevelLockState(this, false, false);
        }
        if (detachNow && this.bridgeHook != null) {
            BridgeHook.detach(this);
        }
        rethrowIfPresent(firstError);
    }

    /** Sets optional MRT {@code glDrawBuffers} attachment enums for a canonical stage. */
    public void setStageDrawBuffers(int stage, int[] buffers) {
        if (!isValidStage(stage)) {
            throw new IllegalArgumentException("Invalid stage ID: " + stage);
        }
        this.stageDrawBuffers[stage] = copyDrawBuffers(buffers);
    }

    /** Sets optional default MRT {@code glDrawBuffers} bound on {@link #beginFrame()}. */
    public void setDefaultDrawBuffers(int[] buffers) {
        this.defaultDrawBuffers = copyDrawBuffers(buffers);
    }

    /** Returns {@code true} between {@link #beginFrame()} and {@link #endFrame()}. */
    public boolean isInFrame() {
        return inFrame;
    }

    /** Returns {@code true} between {@link #beginShadowPass()} and {@link #endShadowPass()}. */
    public boolean isInShadowPass() {
        return inShadowPass;
    }

    /** Returns the currently active {@code STAGE_*} ID, or {@link #STAGE_NONE}. */
    public int getCurrentStage() {
        return currentStage;
    }

    /** Returns {@code true} if {@code depthtex0 -> depthtex1} was copied during the current frame. */
    public boolean isDepthtex1CopiedThisFrame() {
        return depthtex1CopiedThisFrame;
    }

    /** Returns the cumulative number of {@code depthtex1} depth blits that succeeded. */
    public long getDepthtex1CopyCount() {
        return depthtex1CopyCount;
    }

    /** Returns the number of failed {@code depthtex1} depth-blit attempts in the current frame. */
    public int getDepthtex1BlitFailuresThisFrame() {
        return depthtex1BlitFailuresThisFrame;
    }

    /**
     * Returns {@code true} strictly while inside an active stage/phase or shadow pass
     * window and {@code activeStageProgram > 0 || activeStageFbo > 0}.
     */
    public boolean isInterceptActive() {
        return interceptActive;
    }

    /** Returns the active stage shader program ID targeted by {@link #interceptUseProgram(int)}. */
    public int getActiveStageProgram() {
        return activeStageProgram;
    }

    /** Returns the active stage FBO handle targeted by {@link #interceptBindFramebuffer(int, int)}. */
    public int getActiveStageFbo() {
        return activeStageFbo;
    }

    int getActiveStageResolved() {
        return activeStageResolved;
    }

    /** Returns the host draw framebuffer captured when the active frame/pass/stage began. */
    public int getCapturedMainFbo() {
        return capturedMainFbo;
    }

    /** Returns {@code true} when internal OpenGL bypass depth is currently positive. */
    public boolean isBypassActive() {
        return bypassDepth > 0;
    }

    /** Returns the current re-entrant internal OpenGL bypass nesting depth. */
    public int getBypassDepth() {
        return bypassDepth;
    }

    /**
     * Installs an optional {@link ManagedGlStateSync} hook (for example on Minecraft 26.1.2+ where
     * {@code GlStateManager._glBindFramebuffer} caches {@code readFbo} and {@code writeFbo}), or
     * clears it when {@code null}.
     */
    public void setManagedGlStateSync(ManagedGlStateSync sync) {
        this.managedGlStateSync = sync;
    }

    /** Returns the installed {@link ManagedGlStateSync} hook, or {@code null} when unset. */
    public ManagedGlStateSync getManagedGlStateSync() {
        return this.managedGlStateSync;
    }

    /** Increments the re-entrant bypass counter so internal GL calls are not intercepted. */
    public void beginBypass() {
        bypassDepth++;
    }

    /** Decrements the re-entrant bypass counter paired with {@link #beginBypass()}. */
    public void endBypass() {
        if (bypassDepth > 0) {
            bypassDepth--;
        }
    }

    /**
     * Forces draw-scoped program swapping on or off for this bridge instance.
     * When {@code true}, {@link #interceptUseProgram(int)} leaves the vanilla program bound so
     * {@code ShaderInstance.apply()} and {@code Uniform.upload()} never trigger
     * {@code GL_INVALID_OPERATION}, and {@link #onBeforeDraw()} / {@link #onAfterDraw()} bracket
     * each draw call with the active pack program.
     */
    public void setDrawScopedSwap(boolean enabled) {
        this.drawScopedSwap = enabled;
        this.drawScopedSwapExplicit = true;
    }

    /** Clears any per-instance draw-scoped swap override so {@code MarrowBridge.gbufferDrawScopedSwap} governs. */
    public void clearDrawScopedSwapOverride() {
        this.drawScopedSwapExplicit = false;
        this.drawScopedSwap = false;
    }

    /** Returns {@code true} when this bridge swaps programs strictly around each draw call. */
    public boolean isDrawScopedSwap() {
        return drawScopedSwapExplicit ? drawScopedSwap : isEffectiveDrawScopedSwap();
    }

    boolean isEffectiveDrawScopedSwap() {
        if (drawScopedSwapExplicit) {
            return drawScopedSwap;
        }
        return BridgeHook.isDrawScopedSwapEnabled();
    }

    private boolean canUploadToActiveProgram() {
        return drawSwapped || !isEffectiveDrawScopedSwap();
    }

    /**
     * Registers the {@code SymbolTable}-resolved {@code RenderTarget.frameBufferId} field name
     * used by {@link #shouldSuppressBindWrite(Object)}. Returns the previously registered name.
     */
    public static String registerRenderTargetFboField(String fieldName) {
        String prev = renderTargetFboFieldName;
        renderTargetFboFieldName = fieldName;
        renderTargetFboClass = null;
        renderTargetFboGetter = null;
        return prev;
    }

    /** Returns {@code true} if the configured G-buffer FBO was cleared during the current frame. */
    public boolean isGbufferClearedThisFrame() {
        return gbufferClearedThisFrame;
    }

    /** Returns the number of G-buffer geometry draw calls executed with a linked pack program this frame. */
    public long getDrawsInGbufferThisFrame() {
        return drawsInGbuffer;
    }

    /**
     * Returns {@code true} only when at least one draw actually executed with a linked pack program
     * into a cleared G-buffer this frame (preventing empty {@code gbufferFbo} marking when {@code P == 0}).
     */
    public boolean hasRenderedGbufferThisFrame() {
        return drawsInGbuffer > 0L && (gbufferClearedThisFrame || gbufferFbo <= 0);
    }

    /**
     * Returns {@code true} if at least one non-shadow {@code gbuffers_*} program redirect
     * (legacy swap mode) or draw (draw-scoped swap mode) executed this frame.
     */
    public boolean isGeometryDrawnThisFrame() {
        return geometryDrawnThisFrame;
    }

    /** Returns {@link #isGeometryDrawnThisFrame()} and clears the flag to {@code false}. */
    public boolean consumeGeometryDrawnThisFrame() {
        boolean drawn = geometryDrawnThisFrame;
        geometryDrawnThisFrame = false;
        return drawn;
    }

    /**
     * Returns {@code true} if at least one shadow-pass program redirect (legacy swap mode)
     * or draw (draw-scoped swap mode) executed this frame.
     */
    public boolean isShadowDrawnThisFrame() {
        return shadowDrawnThisFrame;
    }

    /** Returns {@link #isShadowDrawnThisFrame()} and clears the flag to {@code false}. */
    public boolean consumeShadowDrawnThisFrame() {
        boolean drawn = shadowDrawnThisFrame;
        shadowDrawnThisFrame = false;
        return drawn;
    }

    /** Returns an immutable snapshot of cumulative interception and pass counters. */
    public InterceptStats getInterceptStats() {
        return new InterceptStats(redirectedPrograms, redirectedFbos, shadowPassesRun, gbufferPhasesRun);
    }

    /** Resets cumulative interception and pass counters to zero. */
    public void resetInterceptStats() {
        redirectedPrograms = 0L;
        redirectedFbos = 0L;
        shadowPassesRun = 0L;
        gbufferPhasesRun = 0L;
    }

    /**
     * Intercepts a vanilla {@code glUseProgram(vanillaProgram)} call. Fast path exits on
     * a single {@code volatile} read so HotSpot inlines it cleanly when inactive.
     */
    public int interceptUseProgram(int vanillaProgram) {
        if (!interceptActive) {
            return vanillaProgram;
        }
        return interceptUseProgramSlow(vanillaProgram);
    }

    private int interceptUseProgramSlow(int vanillaProgram) {
        if (bypassDepth > 0) {
            return vanillaProgram;
        }
        if (isEffectiveDrawScopedSwap()) {
            if (vanillaProgram == 0) {
                lastVanillaProgram = 0;
                lastVanillaProgramKnown = true;
                prevVanillaProgram = 0;
                currentProgram = 0;
                uniformsReappliedProgram = 0;
                resetCapturedVanillaUniforms();
                return 0;
            }
            if (vanillaProgram != prevVanillaProgram) {
                prevVanillaProgram = vanillaProgram;
                resetCapturedVanillaUniforms();
                setIdentity4x4At(this.textureMatrices, 0);
                this.drawUniformDirtyMask |= DIRTY_CHUNK | DIRTY_TEXMAT | DIRTY_SAMPLERS;
            }
            lastVanillaProgram = vanillaProgram;
            lastVanillaProgramKnown = true;
            currentProgram = vanillaProgram;
            return vanillaProgram;
        }
        if (vanillaProgram == 0) {
            currentProgram = 0;
            uniformsReappliedProgram = 0;
            return 0;
        }
        int target = activeStageProgram;
        if (target <= 0) {
            if (vanillaProgram > 0) {
                // Mark the bound GL program unknown without treating the passed-through vanilla
                // program as an active shader-pack program for uniform uploads, so consecutive
                // resolved-zero shadow stages still restore savedShadowProgram and rollback
                // restores savedStageProgram.
                currentProgram = -1;
                uniformsReappliedProgram = 0;
            }
            return vanillaProgram;
        }
        redirectedPrograms++;
        int stage = currentStage;
        int resolved = activeStageResolved;
        if (inShadowPass || isShadowStage(stage) || isShadowStage(resolved)) {
            shadowDrawnThisFrame = true;
        } else if (isGbufferStage(stage)) {
            geometryDrawnThisFrame = true;
        }
        reapplyUniformsIfNeeded(target);
        return target;
    }

    private void resetCapturedVanillaUniforms() {
        hasCapturedChunkOffset = false;
        hasCapturedMv = false;
        hasCapturedProj = false;
        hasCapturedTexMat = false;
        hasCapturedColorMod = false;
        capturedSampler0Unit = 0;
        capturedSampler1Unit = -1;
        capturedSampler2Unit = 2;
    }

    private void reapplyUniformsIfNeeded(int program) {
        if (uniformsReappliedProgram == program) {
            return;
        }
        if (!isValidStage(currentStage)) {
            uniformsReappliedProgram = program;
            return;
        }
        bypassDepth++;
        try {
            if (currentProgram != program) {
                useProgramInternal(program, false);
            }
            uploadGbufferUniforms(program, currentStage, activeStageResolved);
            uniformsReappliedProgram = program;
        } finally {
            bypassDepth--;
        }
    }

    /**
     * Intercepts a vanilla {@code glBindFramebuffer(target, vanillaFbo)} call. Redirects
     * only {@code GL_FRAMEBUFFER} ({@code 0x8D40}) and {@code GL_DRAW_FRAMEBUFFER}
     * ({@code 0x8CA9}) binds targeting {@code capturedMainFbo}; unrelated offscreen scratch
     * FBOs and {@code GL_READ_FRAMEBUFFER} binds pass through unchanged.
     */
    public int interceptBindFramebuffer(int target, int vanillaFbo) {
        if (!interceptActive && !renderLevelFboLocked) {
            return vanillaFbo;
        }
        return interceptBindFramebufferSlow(target, vanillaFbo);
    }

    private int interceptBindFramebufferSlow(int target, int vanillaFbo) {
        int targetFbo = activeStageFbo > 0 ? activeStageFbo : (renderLevelFboLocked ? gbufferFbo : 0);
        if (bypassDepth > 0 || targetFbo <= 0) {
            return vanillaFbo;
        }
        if (target != GL_FRAMEBUFFER && target != GL_DRAW_FRAMEBUFFER) {
            return vanillaFbo;
        }
        if (vanillaFbo == capturedMainFbo && targetFbo != capturedMainFbo) {
            redirectedFbos++;
            stageFboBound = true;
            updateTrackedFbo(target, targetFbo);
            return targetFbo;
        }
        stageFboBound = (vanillaFbo == targetFbo);
        updateTrackedFbo(target, vanillaFbo);
        return vanillaFbo;
    }

    /**
     * Returns {@code true} when a vanilla {@code RenderTarget.bindWrite} (or 1.7.10
     * {@code Framebuffer.bindFramebuffer}) call for {@code vanillaFbo} should be suppressed
     * because the active stage/shadow FBO is already the bound draw framebuffer.
     */
    public boolean shouldSuppressBindWrite(int vanillaFbo) {
        if (!interceptActive && !renderLevelFboLocked) {
            return false;
        }
        return shouldSuppressBindWriteSlow(vanillaFbo);
    }

    private boolean shouldSuppressBindWriteSlow(int vanillaFbo) {
        int targetFbo = activeStageFbo > 0 ? activeStageFbo : (renderLevelFboLocked ? gbufferFbo : 0);
        if (bypassDepth > 0 || targetFbo <= 0) {
            return false;
        }
        if (vanillaFbo == capturedMainFbo && targetFbo != capturedMainFbo) {
            if (!stageFboBound) {
                return false;
            }
            if (!this.fastHostStateRestore && gl.getBoundFramebuffer() != targetFbo) {
                stageFboBound = false;
                return false;
            }
            redirectedFbos++;
            return true;
        }
        return false;
    }

    /**
     * Object overload of {@link #shouldSuppressBindWrite(int)} reading {@code RenderTarget.frameBufferId}
     * via the field name registered by {@link #registerRenderTargetFboField(String)}.
     */
    public boolean shouldSuppressBindWrite(Object renderTarget) {
        if ((!interceptActive && !renderLevelFboLocked) || renderTarget == null || bypassDepth > 0) {
            return false;
        }
        if (activeStageFbo <= 0 && (!renderLevelFboLocked || gbufferFbo <= 0)) {
            return false;
        }
        MethodHandle getter = resolveRenderTargetFboGetter(renderTarget.getClass());
        if (getter == null) {
            return false;
        }
        try {
            int fboId = (int) getter.invokeExact(renderTarget);
            return shouldSuppressBindWriteSlow(fboId);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "GBUFFER_RT_FBO_READ_FAILED", "Failed reading RenderTarget FBO id: " + t);
            return false;
        }
    }

    private static MethodHandle resolveRenderTargetFboGetter(Class<?> cls) {
        if (renderTargetFboClass == cls) {
            return renderTargetFboGetter;
        }
        String fieldName = renderTargetFboFieldName;
        if (fieldName == null || fieldName.isEmpty()) {
            fieldName = "frameBufferId";
        }
        MethodHandle found = null;
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                if (f.getType() == int.class) {
                    f.setAccessible(true);
                    found = lookup.unreflectGetter(f).asType(MethodType.methodType(int.class, Object.class));
                    break;
                }
            } catch (NoSuchFieldException | IllegalAccessException e) {
                // Continue walking superclass chain.
            }
        }
        renderTargetFboGetter = found;
        renderTargetFboClass = cls;
        return found;
    }

    /**
     * Swaps from the currently bound vanilla program to the active stage's pack program
     * immediately before a draw call and uploads any dirty cached uniforms. No-op when inactive
     * or when draw-scoped swapping is disabled.
     */
    public void onBeforeDraw() {
        if (!interceptActive || bypassDepth > 0 || drawSwapped || !isEffectiveDrawScopedSwap()) {
            return;
        }
        Thread owner = this.frameThread;
        if (owner != null && owner != Thread.currentThread()) {
            return;
        }
        int target = activeStageProgram;
        if (target <= 0) {
            return;
        }
        int stage = currentStage;
        int resolvedStage = activeStageResolved;
        int stageFbo = activeStageFbo;
        bypassDepth++;
        try {
            if (stageFbo > 0 && !stageFboBound) {
                if (this.fastHostStateRestore) {
                    this.hasTrackedBoundFbo = false;
                    bindFramebufferInternal(GL_FRAMEBUFFER, stageFbo);
                } else if (gl.getBoundFramebuffer() != stageFbo) {
                    bindFramebufferInternal(GL_FRAMEBUFFER, stageFbo);
                }
                stageFboBound = true;
            }
            if (!lastVanillaProgramKnown) {
                lastVanillaProgram = gl.getBoundProgram();
                lastVanillaProgramKnown = true;
            }
            int vanilla = (lastVanillaProgram != target) ? lastVanillaProgram : 0;
            savedDrawVanillaProgram = vanilla;
            if (currentProgram != target) {
                useProgramInternal(target, false);
            }
            drawSwapped = true;
            BridgeHook.setDrawSwapped(true);
            try {
                uploadDrawUniformsIfNeeded(target, stage, resolvedStage);
            } catch (Throwable t) {
                drawSwapped = false;
                BridgeHook.setDrawSwapped(false);
                Throwable err = t;
                try {
                    if (currentProgram != vanilla) {
                        useProgramInternal(vanilla, false);
                    }
                } catch (Throwable rt) {
                    err = recordRestoreFailure("onBeforeDraw.restoreProgram", err, rt);
                }
                rethrowIfPresent(err);
                return;
            }
            redirectedPrograms++;
            if (inShadowPass || isShadowStage(stage) || isShadowStage(resolvedStage)) {
                shadowDrawnThisFrame = true;
            } else if (isGbufferStage(stage)) {
                geometryDrawnThisFrame = true;
                drawsInGbuffer++;
                if (!warnedUnpopulatedUniforms && !uniforms.hasPopulatedMatrices() && !hasCapturedMv) {
                    warnedUnpopulatedUniforms = true;
                    logWarn(diag, "GBUFFER_UNIFORMS_UNPOPULATED",
                            "G-buffer draw executed with default identity ShaderFrameUniforms and no captured ModelViewMat");
                }
            }
        } finally {
            bypassDepth--;
        }
    }

    /** Restores the vanilla program saved by {@link #onBeforeDraw()} immediately after a draw call. */
    public void onAfterDraw() {
        if (!drawSwapped) {
            return;
        }
        bypassDepth++;
        try {
            if (!inShadowPass
                    && currentStage == STAGE_GBUFFERS_SKYBASIC
                    && !skyVoidDrawnThisFrame
                    && activeStageProgram > 0
                    && currentProgram == activeStageProgram
                    && hasCapturedMv
                    && hasCapturedProj
                    && resolveRenderStage(STAGE_GBUFFERS_SKYBASIC) == MC_RENDER_STAGE_SKY) {
                drawSkyVoidSkirtIfNeeded(activeStageProgram);
            }
            int restore = savedDrawVanillaProgram;
            if (currentProgram != restore) {
                useProgramInternal(restore, false);
            }
        } finally {
            drawSwapped = false;
            BridgeHook.setDrawSwapped(false);
            bypassDepth--;
        }
    }

    /** Observes a vanilla {@code _glUniform1i(location, value)} upload to capture sampler unit indices. */
    public void onGlUniform1i(int location, int value) {
        if (location < 0 || !interceptActive || bypassDepth > 0 || drawSwapped || !isEffectiveDrawScopedSwap()) {
            return;
        }
        int v = ensureLastVanillaProgram();
        if (v <= 0) {
            return;
        }
        int slot = resolveVanillaUniformCacheSlot(v);
        if (location == vLocSampler0[slot]) {
            if (capturedSampler0Unit != value) {
                capturedSampler0Unit = value;
                drawUniformDirtyMask |= DIRTY_SAMPLERS;
            }
        } else if (location == vLocSampler1[slot]) {
            if (capturedSampler1Unit != value) {
                capturedSampler1Unit = value;
                drawUniformDirtyMask |= DIRTY_SAMPLERS;
            }
        } else if (location == vLocSampler2[slot]) {
            if (capturedSampler2Unit != value) {
                capturedSampler2Unit = value;
                drawUniformDirtyMask |= DIRTY_SAMPLERS;
            }
        }
    }

    /** Observes a vanilla {@code _glUniform3(location, FloatBuffer)} upload to capture {@code ChunkOffset}. */
    public void onGlUniform3f(int location, FloatBuffer values) {
        if (location < 0 || values == null || values.remaining() < 3
                || !interceptActive || bypassDepth > 0 || drawSwapped || !isEffectiveDrawScopedSwap()) {
            return;
        }
        int v = ensureLastVanillaProgram();
        if (v <= 0) {
            return;
        }
        int slot = resolveVanillaUniformCacheSlot(v);
        if (location == vLocChunkOffset[slot]) {
            int base = values.position();
            float x = sanitizeFinite(values.get(base));
            float y = sanitizeFinite(values.get(base + 1));
            float z = sanitizeFinite(values.get(base + 2));
            if (!hasCapturedChunkOffset
                    || capturedChunkOffset[0] != x
                    || capturedChunkOffset[1] != y
                    || capturedChunkOffset[2] != z) {
                capturedChunkOffset[0] = x;
                capturedChunkOffset[1] = y;
                capturedChunkOffset[2] = z;
                hasCapturedChunkOffset = true;
                drawUniformDirtyMask |= DIRTY_CHUNK;
            }
        }
    }

    /** Observes a vanilla {@code _glUniform4(location, FloatBuffer)} upload to capture {@code ColorModulator}. */
    public void onGlUniform4f(int location, FloatBuffer values) {
        if (location < 0 || values == null || values.remaining() < 4
                || !interceptActive || bypassDepth > 0 || drawSwapped || !isEffectiveDrawScopedSwap()) {
            return;
        }
        int v = ensureLastVanillaProgram();
        if (v <= 0) {
            return;
        }
        int slot = resolveVanillaUniformCacheSlot(v);
        if (location == vLocColorModulator[slot]) {
            int base = values.position();
            float r = sanitizeFinite(values.get(base));
            float g = sanitizeFinite(values.get(base + 1));
            float b = sanitizeFinite(values.get(base + 2));
            float a = sanitizeFinite(values.get(base + 3));
            if (!hasCapturedColorMod
                    || capturedColorMod[0] != r
                    || capturedColorMod[1] != g
                    || capturedColorMod[2] != b
                    || capturedColorMod[3] != a) {
                capturedColorMod[0] = r;
                capturedColorMod[1] = g;
                capturedColorMod[2] = b;
                capturedColorMod[3] = a;
                hasCapturedColorMod = true;
                drawUniformDirtyMask |= DIRTY_COLOR_MOD;
            }
        }
    }

    /** Observes a vanilla {@code _glUniformMatrix4} upload to capture {@code ModelViewMat}/{@code ProjMat}/{@code TextureMat}. */
    public void onGlUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) {
        if (location < 0 || values == null || values.remaining() < 16
                || !interceptActive || bypassDepth > 0 || drawSwapped || !isEffectiveDrawScopedSwap()) {
            return;
        }
        int v = ensureLastVanillaProgram();
        if (v <= 0) {
            return;
        }
        int slot = resolveVanillaUniformCacheSlot(v);
        if (location == vLocModelView[slot]) {
            if (copyMatrixIfChanged(values, transpose, capturedMv) || !hasCapturedMv) {
                hasCapturedMv = true;
                drawUniformDirtyMask |= DIRTY_MV;
            }
        } else if (location == vLocProj[slot]) {
            if (copyMatrixIfChanged(values, transpose, capturedProj) || !hasCapturedProj) {
                hasCapturedProj = true;
                drawUniformDirtyMask |= DIRTY_PROJ;
            }
        } else if (location == vLocTexMat[slot]) {
            if (copyMatrixIfChanged(values, transpose, capturedTexMat) || !hasCapturedTexMat) {
                hasCapturedTexMat = true;
                System.arraycopy(capturedTexMat, 0, this.textureMatrices, 0, 16);
                drawUniformDirtyMask |= DIRTY_TEXMAT;
            }
        }
    }

    private static boolean copyMatrixIfChanged(FloatBuffer src, boolean transpose, float[] dst) {
        int base = src.position();
        boolean changed = false;
        if (!transpose) {
            for (int i = 0; i < 16; i++) {
                float val = sanitizeFinite(src.get(base + i));
                if (dst[i] != val) {
                    dst[i] = val;
                    changed = true;
                }
            }
        } else {
            for (int col = 0; col < 4; col++) {
                for (int row = 0; row < 4; row++) {
                    float val = sanitizeFinite(src.get(base + row * 4 + col));
                    int di = col * 4 + row;
                    if (dst[di] != val) {
                        dst[di] = val;
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private int ensureLastVanillaProgram() {
        if (lastVanillaProgramKnown) {
            return lastVanillaProgram;
        }
        bypassDepth++;
        try {
            lastVanillaProgram = gl.getBoundProgram();
            lastVanillaProgramKnown = true;
            return lastVanillaProgram;
        } finally {
            bypassDepth--;
        }
    }

    private int resolveVanillaUniformCacheSlot(int vanillaProgram) {
        int start = (vanillaProgram * 0x9E3779B9) & UNIFORM_CACHE_MASK;
        for (int i = 0; i < UNIFORM_CACHE_SLOTS; i++) {
            int slot = (start + i) & UNIFORM_CACHE_MASK;
            int cached = this.cachedVanillaProgId[slot];
            if (cached == vanillaProgram) {
                return slot;
            }
            if (cached == 0) {
                populateVanillaUniformCacheSlot(slot, vanillaProgram);
                return slot;
            }
        }
        populateVanillaUniformCacheSlot(start, vanillaProgram);
        return start;
    }

    private void populateVanillaUniformCacheSlot(int slot, int vanillaProgram) {
        bypassDepth++;
        try {
            this.cachedVanillaProgId[slot] = 0;
            this.vLocChunkOffset[slot] = gl.getUniformLocation(vanillaProgram, "ChunkOffset");
            this.vLocModelView[slot] = gl.getUniformLocation(vanillaProgram, "ModelViewMat");
            this.vLocProj[slot] = gl.getUniformLocation(vanillaProgram, "ProjMat");
            this.vLocTexMat[slot] = gl.getUniformLocation(vanillaProgram, "TextureMat");
            this.vLocSampler0[slot] = gl.getUniformLocation(vanillaProgram, "Sampler0");
            this.vLocSampler1[slot] = gl.getUniformLocation(vanillaProgram, "Sampler1");
            this.vLocSampler2[slot] = gl.getUniformLocation(vanillaProgram, "Sampler2");
            this.vLocColorModulator[slot] = gl.getUniformLocation(vanillaProgram, "ColorModulator");
            this.cachedVanillaProgId[slot] = vanillaProgram;
        } finally {
            bypassDepth--;
        }
    }

    private int resolveDrawUniformCacheSlot(int program) {
        int start = (program * 0x9E3779B9) & UNIFORM_CACHE_MASK;
        for (int i = 0; i < UNIFORM_CACHE_SLOTS; i++) {
            int slot = (start + i) & UNIFORM_CACHE_MASK;
            int cached = this.cachedDrawProgId[slot];
            if (cached == program) {
                return slot;
            }
            if (cached == 0) {
                populateDrawUniformCacheSlot(slot, program);
                return slot;
            }
        }
        populateDrawUniformCacheSlot(start, program);
        return start;
    }

    private void populateDrawUniformCacheSlot(int slot, int program) {
        this.cachedDrawProgId[slot] = 0;
        this.dLocMarrowChunkOffset[slot] = gl.getUniformLocation(program, "marrow_chunk_offset");
        this.dLocChunkOffsetCap[slot] = gl.getUniformLocation(program, "ChunkOffset");
        this.dLocMarrowMv[slot] = gl.getUniformLocation(program, "marrow_ModelViewMatrix");
        this.dLocModelViewMat[slot] = gl.getUniformLocation(program, "ModelViewMat");
        this.dLocMarrowModelView[slot] = gl.getUniformLocation(program, "marrow_model_view");
        this.dLocModelViewMatrix[slot] = gl.getUniformLocation(program, "modelViewMatrix");
        this.dLocMarrowProj[slot] = gl.getUniformLocation(program, "marrow_ProjectionMatrix");
        this.dLocProjMat[slot] = gl.getUniformLocation(program, "ProjMat");
        this.dLocMarrowProjShort[slot] = gl.getUniformLocation(program, "marrow_proj");
        this.dLocProjMatrix[slot] = gl.getUniformLocation(program, "projectionMatrix");
        this.dLocMarrowMvp[slot] = gl.getUniformLocation(program, "marrow_mvp");
        this.dLocMvpMatrix[slot] = gl.getUniformLocation(program, "modelViewProjectionMatrix");
        this.dLocMarrowMvInv[slot] = gl.getUniformLocation(program, "marrow_ModelViewMatrixInverse");
        this.dLocMarrowProjInv[slot] = gl.getUniformLocation(program, "marrow_ProjectionMatrixInverse");
        this.dLocMarrowMvpInv[slot] = gl.getUniformLocation(program, "marrow_mvp_inv");
        this.dLocMarrowNormalMat[slot] = gl.getUniformLocation(program, "marrow_NormalMatrix");
        this.dLocMarrowNormalMatSnake[slot] = gl.getUniformLocation(program, "marrow_normal_mat");
        this.dLocNormalMatrix[slot] = gl.getUniformLocation(program, "normalMatrix");
        this.dLocMarrowTexMat0[slot] = gl.getUniformLocation(program, "marrow_texture_mat0");
        this.dLocMarrowTexMat1[slot] = gl.getUniformLocation(program, "marrow_texture_mat1");
        this.dLocColorModulator[slot] = gl.getUniformLocation(program, "ColorModulator");
        this.dLocGtexture[slot] = gl.getUniformLocation(program, "gtexture");
        this.dLocMarrowTexture[slot] = gl.getUniformLocation(program, "marrow_texture");
        this.dLocTexture[slot] = gl.getUniformLocation(program, "texture");
        this.dLocTex[slot] = gl.getUniformLocation(program, "tex");
        this.dLocSampler0[slot] = gl.getUniformLocation(program, "Sampler0");
        this.dLocLightmap[slot] = gl.getUniformLocation(program, "lightmap");
        this.dLocSampler2[slot] = gl.getUniformLocation(program, "Sampler2");
        this.dLocOverlay[slot] = gl.getUniformLocation(program, "overlay");
        this.dLocSampler1[slot] = gl.getUniformLocation(program, "Sampler1");
        this.cachedDrawProgId[slot] = program;
    }

    private void uploadDrawUniformsIfNeeded(int program, int stage, int resolvedStage) {
        int dirty = this.drawUniformDirtyMask;
        if (this.drawUniformUploadedProgram != program) {
            dirty = DIRTY_ALL;
            this.drawUniformUploadedProgram = program;
        }
        int baseSlot = resolveUniformCacheSlot(program);
        if (dirty == 0) {
            uploadAtlasSizeIfPresent(program, baseSlot, stage, true);
            return;
        }
        int drawSlot = resolveDrawUniformCacheSlot(program);
        if ((dirty & DIRTY_CHUNK) != 0) {
            float cx = hasCapturedChunkOffset ? capturedChunkOffset[0] : this.chunkOffset[0];
            float cy = hasCapturedChunkOffset ? capturedChunkOffset[1] : this.chunkOffset[1];
            float cz = hasCapturedChunkOffset ? capturedChunkOffset[2] : this.chunkOffset[2];
            int l0 = cachedLocChunkOffset[baseSlot];
            if (l0 >= 0) {
                gl.uniform3f(l0, cx, cy, cz);
            }
            int l1 = dLocMarrowChunkOffset[drawSlot];
            if (l1 >= 0 && l1 != l0) {
                gl.uniform3f(l1, cx, cy, cz);
            }
            int l2 = dLocChunkOffsetCap[drawSlot];
            if (l2 >= 0 && l2 != l0 && l2 != l1) {
                gl.uniform3f(l2, cx, cy, cz);
            }
        }
        if ((dirty & DIRTY_MV) != 0 && hasCapturedMv) {
            uploadMat4IfPresent(dLocMarrowMv[drawSlot], capturedMv);
            uploadMat4IfPresent(dLocModelViewMat[drawSlot], capturedMv);
            uploadMat4IfPresent(dLocMarrowModelView[drawSlot], capturedMv);
            uploadMat4IfPresent(dLocModelViewMatrix[drawSlot], capturedMv);
            if (dLocMarrowMvInv[drawSlot] >= 0) {
                invert4x4(capturedMv, scratchInv, drawInvertScratch);
                gl.uniformMatrix4fv(dLocMarrowMvInv[drawSlot], 1, false, scratchInv);
            }
            int ln0 = dLocMarrowNormalMat[drawSlot];
            int ln1 = dLocMarrowNormalMatSnake[drawSlot];
            int ln2 = dLocNormalMatrix[drawSlot];
            if (ln0 >= 0 || ln1 >= 0 || ln2 >= 0) {
                computeNormalMatrix3x3(capturedMv, scratchNormal3);
                GlCallbacks ext = resolveExtendedGl();
                if (ext != null) {
                    if (ln0 >= 0) { ext.uniformMatrix3fv(ln0, false, scratchNormal3); }
                    if (ln1 >= 0 && ln1 != ln0) { ext.uniformMatrix3fv(ln1, false, scratchNormal3); }
                    if (ln2 >= 0 && ln2 != ln0 && ln2 != ln1) { ext.uniformMatrix3fv(ln2, false, scratchNormal3); }
                } else {
                    if (ln0 >= 0) { gl.uniformMatrix3fv(ln0, false, scratchNormal3); }
                    if (ln1 >= 0 && ln1 != ln0) { gl.uniformMatrix3fv(ln1, false, scratchNormal3); }
                    if (ln2 >= 0 && ln2 != ln0 && ln2 != ln1) { gl.uniformMatrix3fv(ln2, false, scratchNormal3); }
                }
            }
        }
        if ((dirty & DIRTY_PROJ) != 0 && hasCapturedProj) {
            uploadMat4IfPresent(dLocMarrowProj[drawSlot], capturedProj);
            uploadMat4IfPresent(dLocProjMat[drawSlot], capturedProj);
            uploadMat4IfPresent(dLocMarrowProjShort[drawSlot], capturedProj);
            uploadMat4IfPresent(dLocProjMatrix[drawSlot], capturedProj);
            if (dLocMarrowProjInv[drawSlot] >= 0) {
                invert4x4(capturedProj, scratchInv, drawInvertScratch);
                gl.uniformMatrix4fv(dLocMarrowProjInv[drawSlot], 1, false, scratchInv);
            }
        }
        if ((dirty & (DIRTY_MV | DIRTY_PROJ)) != 0 && hasCapturedMv && hasCapturedProj) {
            int lm0 = dLocMarrowMvp[drawSlot];
            int lm1 = dLocMvpMatrix[drawSlot];
            int lmi = dLocMarrowMvpInv[drawSlot];
            if (lm0 >= 0 || lm1 >= 0 || lmi >= 0) {
                multiply4x4(capturedProj, capturedMv, scratchMvp);
                uploadMat4IfPresent(lm0, scratchMvp);
                if (lm1 != lm0) {
                    uploadMat4IfPresent(lm1, scratchMvp);
                }
                if (lmi >= 0) {
                    invert4x4(scratchMvp, scratchInv, drawInvertScratch);
                    gl.uniformMatrix4fv(lmi, 1, false, scratchInv);
                }
            }
        }
        if ((dirty & DIRTY_TEXMAT) != 0 && isGbufferStage(stage)) {
            int locTex = cachedLocTexMatrix[baseSlot];
            if (locTex >= 0) {
                gl.uniformMatrix4fv(locTex, TEXTURE_MATRIX_COUNT, false, this.textureMatrices);
            }
            if (dLocMarrowTexMat0[drawSlot] >= 0) {
                System.arraycopy(this.textureMatrices, 0, scratchTexMat0, 0, 16);
                gl.uniformMatrix4fv(dLocMarrowTexMat0[drawSlot], 1, false, scratchTexMat0);
            }
            if (dLocMarrowTexMat1[drawSlot] >= 0) {
                System.arraycopy(this.textureMatrices, 16, scratchTexMat1, 0, 16);
                gl.uniformMatrix4fv(dLocMarrowTexMat1[drawSlot], 1, false, scratchTexMat1);
            }
        }
        if ((dirty & DIRTY_SAMPLERS) != 0) {
            int u0 = capturedSampler0Unit;
            upload1iIfPresent(dLocGtexture[drawSlot], u0);
            upload1iIfPresent(dLocMarrowTexture[drawSlot], u0);
            upload1iIfPresent(dLocTexture[drawSlot], u0);
            upload1iIfPresent(dLocTex[drawSlot], u0);
            upload1iIfPresent(dLocSampler0[drawSlot], u0);
            int u2 = capturedSampler2Unit;
            upload1iIfPresent(dLocLightmap[drawSlot], u2);
            upload1iIfPresent(dLocSampler2[drawSlot], u2);
            int u1 = capturedSampler1Unit >= 0 ? capturedSampler1Unit : (u2 == 1 ? -1 : 1);
            if (u1 >= 0) {
                upload1iIfPresent(dLocOverlay[drawSlot], u1);
                upload1iIfPresent(dLocSampler1[drawSlot], u1);
            }
            bindDefaultPbrSamplersIfPresent(baseSlot, stage);
        }
        uploadAtlasSizeIfPresent(program, baseSlot, stage, true);
        if ((dirty & DIRTY_STAGE_SCALARS) != 0) {
            int locAlpha = cachedLocAlphaTestRef[baseSlot];
            if (locAlpha >= 0) {
                gl.uniform1f(locAlpha, resolveAlphaTestRef(stage, resolvedStage));
            }
            if (isValidStage(stage)) {
                int locEntityColor = cachedLocEntityColor[baseSlot];
                if (locEntityColor >= 0) {
                    gl.uniform4f(
                            locEntityColor,
                            sanitizeFinite(this.uniforms.entityColor[0]),
                            sanitizeFinite(this.uniforms.entityColor[1]),
                            sanitizeFinite(this.uniforms.entityColor[2]),
                            sanitizeFinite(this.uniforms.entityColor[3]));
                }
                int locEntityId = cachedLocEntityId[baseSlot];
                if (locEntityId >= 0) {
                    gl.uniform1i(locEntityId, this.entityId);
                }
            }
        }
        if ((dirty & DIRTY_RENDER_STAGE) != 0 && isValidStage(stage)) {
            uploadRenderStageForSlotIfDirty(baseSlot, stage);
        }
        if ((dirty & DIRTY_COLOR_MOD) != 0 && hasCapturedColorMod) {
            int lcm = dLocColorModulator[drawSlot];
            if (lcm >= 0) {
                gl.uniform4f(lcm, capturedColorMod[0], capturedColorMod[1], capturedColorMod[2], capturedColorMod[3]);
            }
        }
        this.drawUniformDirtyMask = 0;
    }

    private void uploadMat4IfPresent(int loc, float[] mat16) {
        if (loc >= 0) {
            gl.uniformMatrix4fv(loc, 1, false, mat16);
        }
    }

    private void upload1iIfPresent(int loc, int val) {
        if (loc >= 0) {
            gl.uniform1i(loc, val);
        }
    }

    /**
     * Computes the inverse-transpose of the upper-left 3x3 of a column-major 4x4 matrix
     * into column-major {@code out9} (falling back to 3x3 identity when singular).
     */
    public static void computeNormalMatrix3x3(float[] mv16, float[] out9) {
        validateMatrix(mv16, "mv16");
        if (out9 == null || out9.length < 9) {
            throw new IllegalArgumentException("out9 must have length >= 9");
        }
        double m00 = mv16[0]; double m10 = mv16[1]; double m20 = mv16[2];
        double m01 = mv16[4]; double m11 = mv16[5]; double m21 = mv16[6];
        double m02 = mv16[8]; double m12 = mv16[9]; double m22 = mv16[10];
        double c00 = m11 * m22 - m12 * m21;
        double c01 = -(m10 * m22 - m12 * m20);
        double c02 = m10 * m21 - m11 * m20;
        double det = m00 * c00 + m01 * c01 + m02 * c02;
        if (!Double.isFinite(det) || Math.abs(det) < 1.0e-12) {
            Arrays.fill(out9, 0, 9, 0.0f);
            out9[0] = 1.0f;
            out9[4] = 1.0f;
            out9[8] = 1.0f;
            return;
        }
        double inv = 1.0 / det;
        double c10 = -(m01 * m22 - m02 * m21);
        double c11 = m00 * m22 - m02 * m20;
        double c12 = -(m00 * m21 - m01 * m20);
        double c20 = m01 * m12 - m02 * m11;
        double c21 = -(m00 * m12 - m02 * m10);
        double c22 = m00 * m11 - m01 * m10;
        out9[0] = sanitizeFinite((float) (c00 * inv));
        out9[1] = sanitizeFinite((float) (c10 * inv));
        out9[2] = sanitizeFinite((float) (c20 * inv));
        out9[3] = sanitizeFinite((float) (c01 * inv));
        out9[4] = sanitizeFinite((float) (c11 * inv));
        out9[5] = sanitizeFinite((float) (c21 * inv));
        out9[6] = sanitizeFinite((float) (c02 * inv));
        out9[7] = sanitizeFinite((float) (c12 * inv));
        out9[8] = sanitizeFinite((float) (c22 * inv));
    }

    void ensureShadowInterceptWindow(int fbo, int stage) {
        int resolvedFbo = fbo > 0 ? fbo : shadowFbo;
        int resolvedStage = resolveStageId(stage);
        int prog = resolvedStage > STAGE_NONE ? stagePrograms[resolvedStage] : 0;
        activeStageFbo = resolvedFbo;
        activeStageProgram = prog;
        activeStageResolved = resolvedStage;
        uniformsReappliedProgram = 0;
        interceptActive = resolvedFbo > 0 || prog > 0;
    }

    void restoreInterceptWindow(int prevFbo, int prevProg, int prevResolved, boolean prevIntercept) {
        activeStageFbo = prevFbo;
        activeStageProgram = prevProg;
        activeStageResolved = prevResolved;
        uniformsReappliedProgram = 0;
        interceptActive = prevIntercept && (prevFbo > 0 || prevProg > 0);
    }

    /** Alias for {@link #beginStage(int)} matching patch-plan phase hook terminology. */
    public int beginPhase(int stage) {
        return beginStage(stage);
    }

    /**
     * Classifies {@code renderTypeName} via {@link #classifyRenderTypeName(String, boolean)}
     * (honoring {@link #isInShadowPass()}) and enters the resolved stage.
     *
     * @return the resolved OpenGL program ID ({@code > 0}), or {@code 0} when disabled or ignored.
     */
    public int beginRenderType(String renderTypeName) {
        if (!enabled) {
            return 0;
        }
        int stage = classifyRenderTypeName(renderTypeName, inShadowPass);
        return stage == STAGE_NONE ? 0 : beginStage(stage, renderStageForRenderType(renderTypeName, stage));
    }

    /** Alias for {@link #endStage()} matching patch-plan phase hook terminology. */
    public void endPhase() {
        endStage();
    }

    /** Immutable snapshot of cumulative {@link ShaderGbufferBridge} interception counters. */
    public static final class InterceptStats {
        /** Number of vanilla {@code glUseProgram} calls redirected to an active stage program. */
        public final long redirectedPrograms;
        /** Number of vanilla main-target framebuffer binds redirected or suppressed. */
        public final long redirectedFbos;
        /** Number of shadow passes entered via {@link #beginShadowPass()}. */
        public final long shadowPassesRun;
        /** Number of G-buffer phases entered with interception active. */
        public final long gbufferPhasesRun;

        /** Creates an immutable interception statistics snapshot. */
        public InterceptStats(
                long redirectedPrograms,
                long redirectedFbos,
                long shadowPassesRun,
                long gbufferPhasesRun) {
            this.redirectedPrograms = redirectedPrograms;
            this.redirectedFbos = redirectedFbos;
            this.shadowPassesRun = shadowPassesRun;
            this.gbufferPhasesRun = gbufferPhasesRun;
        }

        public long redirectedPrograms() {
            return redirectedPrograms;
        }

        public long redirectedFbos() {
            return redirectedFbos;
        }

        public long shadowPassesRun() {
            return shadowPassesRun;
        }

        public long gbufferPhasesRun() {
            return gbufferPhasesRun;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof InterceptStats)) {
                return false;
            }
            InterceptStats other = (InterceptStats) obj;
            return redirectedPrograms == other.redirectedPrograms
                    && redirectedFbos == other.redirectedFbos
                    && shadowPassesRun == other.shadowPassesRun
                    && gbufferPhasesRun == other.gbufferPhasesRun;
        }

        @Override
        public int hashCode() {
            int result = Long.hashCode(redirectedPrograms);
            result = 31 * result + Long.hashCode(redirectedFbos);
            result = 31 * result + Long.hashCode(shadowPassesRun);
            result = 31 * result + Long.hashCode(gbufferPhasesRun);
            return result;
        }

        @Override
        public String toString() {
            return "InterceptStats{redirectedPrograms=" + redirectedPrograms
                    + ", redirectedFbos=" + redirectedFbos
                    + ", shadowPassesRun=" + shadowPassesRun
                    + ", gbufferPhasesRun=" + gbufferPhasesRun + '}';
        }
    }

    // -----------------------------------------------------------------------
    // Stage transition state machine
    // -----------------------------------------------------------------------

    /**
     * Begins a shader-wrapped frame, saving the host framebuffer, program, and
     * viewport, binding {@code gbufferFbo} when configured, and resetting
     * per-frame stage and {@code depthtex1} flags. If binding fails after mutating
     * OpenGL state, restores the saved read/draw framebuffers and resets frame state
     * before rethrowing.
     */
    public void beginFrame() {
        if (!enabled) {
            return;
        }
        Thread self = Thread.currentThread();
        boolean reentrant = false;
        synchronized (lifecycleLock) {
            if (!enabled) {
                return;
            }
            if (inFrame || enteringScope) {
                reentrant = true;
            } else {
                frameThread = self;
                enteringScope = true;
            }
        }
        if (reentrant) {
            logWarn(diag, "GBUFFER_FRAME_REENTRANT", "beginFrame called while already inside a frame");
            return;
        }
        boolean committedFrame = false;
        boolean needClearFlags = false;
        boolean hadRenderLevelLock = false;
        bypassDepth++;
        try {
            final boolean fast = this.fastHostStateRestore;
            int snapFbo;
            int snapReadFbo;
            int snapProgram;
            boolean gotViewport;
            if (fast && this.hasWarmFrameSnapshot && viewportWidth > 0 && viewportHeight > 0) {
                snapFbo = this.warmFrameDrawFbo;
                snapReadFbo = this.warmFrameReadFbo;
                snapProgram = this.warmFrameProgram;
                savedFrameViewport[0] = 0;
                savedFrameViewport[1] = 0;
                savedFrameViewport[2] = viewportWidth;
                savedFrameViewport[3] = viewportHeight;
                gotViewport = true;
            } else {
                snapFbo = gl.getBoundFramebuffer();
                snapReadFbo = gl.getBoundReadFramebuffer();
                snapProgram = gl.getBoundProgram();
                gotViewport = gl.getViewport(savedFrameViewport);
                if (gotViewport && savedFrameViewport[0] == 0 && savedFrameViewport[1] == 0
                        && savedFrameViewport[2] > 0 && savedFrameViewport[3] > 0) {
                    this.warmFrameDrawFbo = snapFbo;
                    this.warmFrameReadFbo = snapReadFbo;
                    this.warmFrameProgram = snapProgram;
                    this.hasWarmFrameSnapshot = true;
                }
            }
            int nextViewportW = viewportWidth;
            int nextViewportH = viewportHeight;
            if (gotViewport) {
                if (savedFrameViewport[2] > 0 && savedFrameViewport[3] > 0) {
                    nextViewportW = savedFrameViewport[2];
                    nextViewportH = savedFrameViewport[3];
                }
            } else {
                savedFrameViewport[0] = 0;
                savedFrameViewport[1] = 0;
                savedFrameViewport[2] = viewportWidth;
                savedFrameViewport[3] = viewportHeight;
            }

            synchronized (lifecycleLock) {
                if (!enabled) {
                    enteringScope = false;
                    pendingDisableRestore = false;
                    frameThread = null;
                    clearDisabledPackState();
                    return;
                }
                savedFrameFbo = snapFbo;
                savedFrameReadFbo = snapReadFbo;
                savedFrameProgram = snapProgram;
                currentProgram = snapProgram;
                viewportWidth = nextViewportW;
                viewportHeight = nextViewportH;
                hasSavedFrameViewport = true;
                inShadowPass = false;
                currentStage = STAGE_NONE;
                sawOpaqueStageThisFrame = false;
                skyVoidDrawnThisFrame = false;
                depthtex1CopiedThisFrame = false;
                flushPendingTextureDimInvalidation();
                lastUploadedAtlasProg = 0;
                depthtex1BlitFailuresThisFrame = 0;
                depthtex1BlitWarnedThisFrame = false;
                geometryDrawnThisFrame = false;
                shadowDrawnThisFrame = false;
                gbufferClearedThisFrame = false;
                drawsInGbuffer = 0L;
                drawSwapped = false;
                savedDrawVanillaProgram = 0;
                lastVanillaProgram = snapProgram;
                prevVanillaProgram = snapProgram;
                lastVanillaProgramKnown = false;
                stageFboBound = false;
                hasSavedFrameStageFbo = false;
                savedFrameStageDrawFbo = 0;
                savedFrameStageReadFbo = 0;
                renderStageOverride = -1;
                layerRenderStage = -1;
                Arrays.fill(cachedLastRenderStage, -1);
                drawUniformUploadedProgram = 0;
                drawUniformDirtyMask = DIRTY_ALL;
                resetCapturedVanillaUniforms();
                stageUsedCustomDrawBuffers = false;
                gbufferUsedCustomDrawBuffers = false;
                hadRenderLevelLock = renderLevelFboLockPending || renderLevelFboLocked;
                renderLevelFboLockPending = false;
                renderLevelFboLocked = false;
                renderLevelFboBoundByLock = false;
                hasRenderLevelSavedFbo = false;
                renderLevelSavedDrawFbo = 0;
                renderLevelSavedReadFbo = 0;
                capturedMainFbo = snapFbo;
                activeStageProgram = 0;
                activeStageFbo = 0;
                activeStageResolved = STAGE_NONE;
                uniformsReappliedProgram = 0;
                interceptActive = false;
                activeGbufferFbo = gbufferFbo > 0 ? gbufferFbo : snapFbo;
                frameThread = self;
                inFrame = true;
                enteringScope = false;
                committedFrame = true;
            }

            if (hadRenderLevelLock) {
                BridgeHook.setRenderLevelLockState(this, false, false);
            }
            this.trackedDrawFbo = snapFbo;
            this.trackedReadFbo = snapReadFbo;
            this.hasTrackedBoundFbo = true;
            clearTransientGlCache();
            this.hasTrackedViewport = gotViewport;
            if (gotViewport) {
                this.trackedVpX = savedFrameViewport[0];
                this.trackedVpY = savedFrameViewport[1];
                this.trackedVpW = savedFrameViewport[2];
                this.trackedVpH = savedFrameViewport[3];
            }
            BridgeHook.attachIfListenerPresent(this);
            uniforms.setViewport(nextViewportW, nextViewportH);
            syncRenderDistanceFromBridgeFrameView();

            boolean boundGbuffer = false;
            try {
                if (gbufferFbo > 0 && (gbufferFbo != snapFbo || gbufferFbo != snapReadFbo)) {
                    bindFramebufferInternal(GL_FRAMEBUFFER, gbufferFbo);
                    boundGbuffer = true;
                }
                if (gbufferFbo > 0) {
                    clearGbufferAttachmentsInBeginFrame(nextViewportW, nextViewportH);
                }
                if (defaultDrawBuffers != null && gbufferFbo > 0) {
                    drawBuffersInternal(defaultDrawBuffers);
                }
                if (boundGbuffer && isEffectiveDrawScopedSwap()) {
                    Throwable restoreErr = restoreReadDrawFramebuffers(
                            "beginFrame.clearRestore", savedFrameReadFbo, savedFrameFbo, null);
                    if (restoreErr != null) {
                        needClearFlags = true;
                        rethrowIfPresent(restoreErr);
                    }
                    boundGbuffer = false;
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    needClearFlags = true;
                    throw (VirtualMachineError) t;
                }
                Throwable err = t;
                if (boundGbuffer || gbufferFbo > 0) {
                    err = restoreReadDrawFramebuffers("beginFrame", savedFrameReadFbo, savedFrameFbo, err);
                }
                needClearFlags = true;
                rethrowIfPresent(err);
            }
        } finally {
            bypassDepth--;
            if (!committedFrame) {
                synchronized (lifecycleLock) {
                    if (enteringScope && !inFrame && frameThread == self) {
                        enteringScope = false;
                        pendingDisableRestore = false;
                        frameThread = null;
                        if (!enabled) {
                            clearDisabledPackState();
                        }
                    }
                }
            }
            if (needClearFlags) {
                clearAllStateFlags();
            }
        }
    }

    /**
     * Advances {@link #getUniforms()} smoothing and timers by {@code frameTimeSec}
     * and begins the frame. Immediately returns with zero GL calls when disabled.
     */
    public void beginFrame(float frameTimeSec) {
        if (!enabled) {
            return;
        }
        uniforms.advanceFrame(frameTimeSec);
        beginFrame();
    }

    /**
     * Enters the shadow pass: saves the currently bound FBO, program, and
     * viewport, computes {@code shadowModelView} and {@code shadowProjection}
     * (when auto-compute is enabled), binds {@code shadowFbo}, sets the square
     * shadow viewport, and activates the {@link #STAGE_SHADOW} program if present.
     *
     * <p>Always pair with {@link #endShadowPass()} inside a {@code try/finally}
     * block so host FBO, viewport, and program are restored even if an exception
     * is thrown during rendering or midway through setup.
     *
     * @return {@code true} when the shadow pass was entered; {@code false} when
     *         disabled, already active, or {@code shadowFbo} is not configured.
     */
    public boolean beginShadowPass() {
        return beginShadowPass(-1);
    }

    /**
     * Enters the shadow pass with an explicit {@code observedDrawFbo} captured from
     * {@code GL_DRAW_FRAMEBUFFER_BINDING} before shadow setup (pass {@code -1} to query
     * {@link GlCallbacks#getBoundFramebuffer()} directly).
     */
    public boolean beginShadowPass(int observedDrawFbo) {
        return beginShadowPass(observedDrawFbo, Integer.MIN_VALUE, Integer.MIN_VALUE, false, null);
    }

    boolean beginShadowPassFromTracked() {
        int vw = this.viewportWidth;
        int vh = this.viewportHeight;
        if (vw > 0 && vh > 0) {
            this.scratchStageViewport[0] = 0;
            this.scratchStageViewport[1] = 0;
            this.scratchStageViewport[2] = vw;
            this.scratchStageViewport[3] = vh;
            return beginShadowPass(
                    this.trackedDrawFbo, this.trackedReadFbo, this.currentProgram, true, this.scratchStageViewport);
        }
        return beginShadowPass(this.trackedDrawFbo, this.trackedReadFbo, this.currentProgram, false, null);
    }

    boolean beginShadowPass(
            int observedDrawFbo,
            int observedReadFbo,
            int observedProgram,
            boolean hasObservedViewport,
            int[] observedViewport) {
        if (!enabled) {
            return false;
        }
        if (inShadowPass) {
            logWarn(diag, "GBUFFER_SHADOW_REENTRANT", "beginShadowPass called while already in shadow pass");
            return false;
        }
        if (shadowFbo <= 0) {
            logWarn(diag, "GBUFFER_SHADOW_NO_FBO", "beginShadowPass skipped: shadowFbo is not configured");
            return false;
        }

        Thread self = Thread.currentThread();
        boolean claimedScope = false;
        boolean reentrant = false;
        synchronized (lifecycleLock) {
            if (!enabled) {
                return false;
            }
            if (inShadowPass) {
                reentrant = true;
            } else if (!inFrame && !enteringScope) {
                if (frameThread == null) {
                    frameThread = self;
                }
                enteringScope = true;
                claimedScope = true;
            }
        }
        if (reentrant) {
            logWarn(diag, "GBUFFER_SHADOW_REENTRANT", "beginShadowPass called while already in shadow pass");
            return false;
        }

        boolean committedShadow = false;
        boolean needClearShadow = false;
        bypassDepth++;
        try {
            boolean reuseObserved = observedDrawFbo >= 0
                    && observedReadFbo != Integer.MIN_VALUE
                    && observedProgram != Integer.MIN_VALUE;
            savedShadowFbo = reuseObserved ? observedDrawFbo : gl.getBoundFramebuffer();
            savedShadowReadFbo = reuseObserved ? observedReadFbo : gl.getBoundReadFramebuffer();
            savedShadowProgram = reuseObserved ? observedProgram : gl.getBoundProgram();
            currentProgram = savedShadowProgram;
            boolean gotShadowViewport;
            if (reuseObserved && hasObservedViewport && observedViewport != null && observedViewport.length >= 4) {
                savedShadowViewport[0] = observedViewport[0];
                savedShadowViewport[1] = observedViewport[1];
                savedShadowViewport[2] = observedViewport[2];
                savedShadowViewport[3] = observedViewport[3];
                gotShadowViewport = true;
            } else {
                gotShadowViewport = gl.getViewport(savedShadowViewport);
            }
            if (!gotShadowViewport) {
                if (hasSavedFrameViewport) {
                    savedShadowViewport[0] = savedFrameViewport[0];
                    savedShadowViewport[1] = savedFrameViewport[1];
                    savedShadowViewport[2] = savedFrameViewport[2];
                    savedShadowViewport[3] = savedFrameViewport[3];
                } else {
                    savedShadowViewport[0] = 0;
                    savedShadowViewport[1] = 0;
                    savedShadowViewport[2] = viewportWidth;
                    savedShadowViewport[3] = viewportHeight;
                }
            }
            hasSavedShadowViewport = true;

            prevShadowCapturedMainFbo = capturedMainFbo;
            hasPrevShadowCapturedMainFbo = true;
            int baseDraw = observedDrawFbo >= 0 ? observedDrawFbo : savedShadowFbo;
            capturedMainFbo = (inFrame && baseDraw == activeGbufferFbo) ? savedFrameFbo : baseDraw;

            synchronized (lifecycleLock) {
                if (claimedScope && !enabled) {
                    enteringScope = false;
                    pendingDisableRestore = false;
                    if (!inFrame && currentStage == STAGE_NONE && frameThread == self) {
                        frameThread = null;
                        clearDisabledPackState();
                    }
                    hasSavedShadowViewport = false;
                    capturedMainFbo = prevShadowCapturedMainFbo;
                    hasPrevShadowCapturedMainFbo = false;
                    return false;
                }
                if (!inFrame && frameThread == null) {
                    frameThread = self;
                }
                inShadowPass = true;
                if (claimedScope) {
                    enteringScope = false;
                }
                committedShadow = true;
            }

            if (autoComputeShadowMatrices) {
                uniforms.computeShadowMatrices(
                        uniforms.sunAngle, sunPathRotationDeg, shadowDistance, shadowIntervalSize);
            }

            BridgeHook.attachIfListenerPresent(this);
            try {
                boolean drawScoped = isEffectiveDrawScopedSwap();
                if (!this.hasTrackedBoundFbo) {
                    this.trackedDrawFbo = savedShadowFbo;
                    this.trackedReadFbo = savedShadowReadFbo;
                    this.hasTrackedBoundFbo = true;
                }
                bindFramebufferInternal(GL_FRAMEBUFFER, shadowFbo);
                viewportInternal(0, 0, shadowResolution, shadowResolution);
                resetChunkOffset();
                resetRenderStages();
                int shadowProg = resolveProgramId(STAGE_SHADOW, stagePrograms);
                if (shadowProg > 0 && !drawScoped) {
                    useProgramInternal(shadowProg, false);
                    uploadGbufferUniforms(shadowProg, STAGE_SHADOW, STAGE_SHADOW);
                }
                int[] shadowBufs = stageDrawBuffers[STAGE_SHADOW];
                if (shadowBufs != null) {
                    drawBuffersInternal(shadowBufs);
                }
                stageFboBound = true;
                if (drawScoped) {
                    lastVanillaProgramKnown = false;
                    prevVanillaProgram = 0;
                    resetCapturedVanillaUniforms();
                    drawUniformUploadedProgram = 0;
                    drawUniformDirtyMask = DIRTY_ALL;
                }
                boolean shadowIntercept = shadowProg > 0 || shadowFbo > 0;
                synchronized (lifecycleLock) {
                    currentStage = STAGE_SHADOW;
                    activeStageFbo = shadowFbo;
                    activeStageProgram = shadowProg;
                    activeStageResolved = shadowProg > 0 ? STAGE_SHADOW : STAGE_NONE;
                    uniformsReappliedProgram = 0;
                    if (enabled && !pendingDisableRestore) {
                        interceptActive = shadowIntercept;
                    } else {
                        interceptActive = false;
                        if (inFrame || inShadowPass) {
                            pendingDisableRestore = true;
                        }
                    }
                }
                shadowPassesRun++;
                return true;
            } catch (Throwable t) {
                interceptActive = false;
                if (t instanceof VirtualMachineError) {
                    needClearShadow = true;
                    throw (VirtualMachineError) t;
                }
                try {
                    endShadowPass();
                } catch (Throwable restoreErr) {
                    recordRestoreFailure("beginShadowPass.unwind", t, restoreErr);
                }
                rethrowIfPresent(t);
                return false;
            }
        } finally {
            bypassDepth--;
            if (claimedScope && !committedShadow) {
                synchronized (lifecycleLock) {
                    if (enteringScope && !inShadowPass && frameThread == self) {
                        enteringScope = false;
                        pendingDisableRestore = false;
                        if (!inFrame && currentStage == STAGE_NONE) {
                            frameThread = null;
                            if (!enabled) {
                                clearDisabledPackState();
                            }
                        }
                    }
                }
            }
            if (needClearShadow) {
                synchronized (lifecycleLock) {
                    if (!inFrame && currentStage == STAGE_NONE) {
                        frameThread = null;
                        pendingDisableRestore = false;
                    }
                    inShadowPass = false;
                }
            }
        }
    }

    /**
     * Exits the shadow pass and restores the FBO, viewport, and program saved by
     * {@link #beginShadowPass()}. Safe to call in {@code finally} blocks and a
     * no-op when disabled or when no shadow pass is active.
     */
    public void endShadowPass() {
        if (!inShadowPass) {
            return;
        }
        synchronized (lifecycleLock) {
            if ((!enabled && !pendingDisableRestore) || !inShadowPass) {
                return;
            }
        }
        interceptActive = false;
        activeStageProgram = 0;
        activeStageFbo = 0;
        activeStageResolved = STAGE_NONE;
        uniformsReappliedProgram = 0;
        Throwable firstError = null;
        bypassDepth++;
        try {
            try {
                if (hasSavedShadowViewport) {
                    try {
                        gl.viewport(
                                savedShadowViewport[0],
                                savedShadowViewport[1],
                                savedShadowViewport[2],
                                savedShadowViewport[3]);
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endShadowPass.viewport", firstError, t);
                    }
                }
                firstError = restoreWaterEntityAttribIfNeeded("endShadowPass", firstError);
                firstError = restoreDrawSwappedIfNeeded("endShadowPass", firstError);
                if (!isEffectiveDrawScopedSwap()) {
                    if (savedShadowProgram != currentProgram || !this.fastHostStateRestore) {
                        try {
                            useProgramInternal(savedShadowProgram, true);
                        } catch (Throwable t) {
                            firstError = recordRestoreFailure("endShadowPass.useProgram", firstError, t);
                        }
                    } else {
                        clearCachedProgramIfNeeded(this.managedGlStateSync, -1, savedShadowProgram);
                    }
                }
            } finally {
                firstError = restoreReadDrawFramebuffers(
                        "endShadowPass", savedShadowReadFbo, savedShadowFbo, firstError);
                if (inFrame && gbufferFbo > 0 && savedShadowFbo == gbufferFbo
                        && defaultDrawBuffers != null && stageDrawBuffers[STAGE_SHADOW] != null) {
                    try {
                        drawBuffersInternal(defaultDrawBuffers);
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endShadowPass.drawBuffers", firstError, t);
                    }
                }
                if (!inFrame && !renderLevelFboLocked) {
                    this.hasTrackedBoundFbo = false;
                }
                clearTransientGlCache();
            }
        } finally {
            capturedMainFbo = hasPrevShadowCapturedMainFbo
                    ? prevShadowCapturedMainFbo
                    : (inFrame ? savedFrameFbo : 0);
            hasPrevShadowCapturedMainFbo = false;
            currentStage = STAGE_NONE;
            hasSavedShadowViewport = false;
            stageFboBound = false;
            resetChunkOffset();
            resetRenderStages();
            drawUniformUploadedProgram = 0;
            interceptActive = false;
            bypassDepth--;
            boolean detachNow = false;
            synchronized (lifecycleLock) {
                if (!inFrame) {
                    frameThread = null;
                    pendingDisableRestore = false;
                    detachNow = !enabled;
                    if (detachNow) {
                        clearDisabledPackState();
                    }
                }
                inShadowPass = false;
            }
            if (detachNow && this.bridgeHook != null) {
                BridgeHook.detach(this);
            }
        }
        rethrowIfPresent(firstError);
    }

    /**
     * Enters a canonical shader stage, resolving its program through the OptiFine
     * fallback chain and binding any configured MRT draw buffers.
     *
     * <p>When transitioning from any opaque G-buffer stage into
     * {@link #STAGE_GBUFFERS_WATER} or {@link #STAGE_GBUFFERS_HAND_WATER}, copies
     * {@code depthtex0 -> depthtex1} at most once per frame before activating the
     * translucent shader program. If binding, uniform upload, or {@code drawBuffers}
     * throws, rolls back the program, framebuffer, and intercept state before rethrowing.
     *
     * @return the resolved OpenGL program ID ({@code > 0}), or {@code 0} when
     *         disabled, invalid, or unresolved.
     */
    public int beginStage(int stage) {
        return beginStageInternal(stage, -1, false);
    }

    /**
     * Enters {@code stage} with a layer-derived {@code MC_RENDER_STAGE_*} ordinal ({@code 0..23},
     * or {@code -1} to fall back to {@link #defaultRenderStageForGbufferStage(int)}). Any explicit
     * override set via {@link #setRenderStageOverride(int)} takes precedence over the layer ordinal
     * until cleared or reset by switching to a different stage.
     *
     * @return the resolved OpenGL program ID ({@code > 0}), or {@code 0} when disabled or invalid.
     */
    public int beginStage(int stage, int layerRenderStage) {
        if (layerRenderStage < -1 || layerRenderStage > MAX_MC_RENDER_STAGE) {
            throw new IllegalArgumentException(
                    "layerRenderStage out of range [-1.." + MAX_MC_RENDER_STAGE + "]: " + layerRenderStage);
        }
        return beginStageInternal(stage, layerRenderStage, true);
    }

    private int beginStageInternal(int stage, int nextLayerRenderStage, boolean hasLayerRenderStage) {
        if (!enabled) {
            return 0;
        }
        if (!isValidStage(stage)) {
            logWarn(diag, "GBUFFER_STAGE_INVALID", "beginStage ignored invalid stage ID: " + stage);
            return 0;
        }

        Thread self = Thread.currentThread();
        boolean claimedStandalone = false;
        boolean committedStandalone = false;
        boolean reentrant = false;
        boolean unwindToSkip = false;
        synchronized (lifecycleLock) {
            if (!enabled) {
                return 0;
            }
            if (enteringScope) {
                reentrant = true;
            } else if (!inShadowPass && stageProgramsFullyResolved && stagePrograms[stage] <= 0) {
                if (currentStage == STAGE_NONE) {
                    return 0;
                }
                unwindToSkip = true;
            } else if (!inFrame && !inShadowPass && currentStage == STAGE_NONE) {
                if (frameThread == null) {
                    frameThread = self;
                }
                enteringScope = true;
                claimedStandalone = true;
            }
        }
        if (reentrant) {
            logWarn(diag, "GBUFFER_STAGE_REENTRANT", "beginStage called while another scope is entering");
            return 0;
        }
        if (unwindToSkip) {
            endStage();
            return 0;
        }

        bypassDepth++;
        try {
            if (!inShadowPass
                    && isTranslucentWaterStage(stage)
                    && !(stageProgramsFullyResolved && stagePrograms[stage] <= 0)
                    && sawOpaqueStageThisFrame
                    && !depthtex1CopiedThisFrame
                    && depthtex1BlitFailuresThisFrame < MAX_DEPTH_BLIT_FAILURES_PER_FRAME) {
                int dstFbo = resolveDepthtex1TargetFbo();
                if (dstFbo > 0) {
                    int srcFbo = inFrame
                            ? activeGbufferFbo
                            : (gbufferFbo > 0
                                    ? gbufferFbo
                                    : (this.fastHostStateRestore && this.hasTrackedBoundFbo
                                            ? this.trackedDrawFbo
                                            : gl.getBoundFramebuffer()));
                    if (srcFbo != dstFbo && viewportWidth > 0 && viewportHeight > 0) {
                        try {
                            int rRead = (this.fastHostStateRestore && this.hasTrackedBoundFbo) ? this.trackedReadFbo : -1;
                            int rDraw = (this.fastHostStateRestore && this.hasTrackedBoundFbo) ? this.trackedDrawFbo : -1;
                            blitDepthWithRestoreHint(gl, srcFbo, dstFbo, viewportWidth, viewportHeight, viewportWidth, viewportHeight, rRead, rDraw);
                            depthtex1CopiedThisFrame = true;
                            depthtex1CopyCount++;
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                            depthtex1BlitFailuresThisFrame++;
                            if (!depthtex1BlitWarnedThisFrame) {
                                depthtex1BlitWarnedThisFrame = true;
                                logWarn(diag, "GBUFFER_DEPTHTEX1_BLIT_FAILED",
                                        "depthtex1 blitDepth(" + srcFbo + " -> " + dstFbo + ", "
                                                + viewportWidth + "x" + viewportHeight + ") failed: " + t);
                            }
                        }
                    }
                }
            }

            int prevStage = currentStage;
            int prevProgram = currentProgram;
            int prevActiveFbo = activeStageFbo;
            int prevActiveProg = activeStageProgram;
            int prevActiveResolved = activeStageResolved;
            boolean prevIntercept = interceptActive;
            int prevSavedStageProgram = savedStageProgram;
            int prevRenderStageOverride = this.renderStageOverride;
            int prevLayerRenderStage = this.layerRenderStage;
            int prevCapturedMainFbo = capturedMainFbo;
            boolean prevStageFboBound = stageFboBound;
            boolean prevStageCustomBufs = stageUsedCustomDrawBuffers;
            boolean prevGbufferCustomBufs = gbufferUsedCustomDrawBuffers;
            boolean wasStageNone = (currentStage == STAGE_NONE);
            boolean boundStandaloneFbo = false;
            boolean hasStandaloneRollbackFbo = false;
            int standaloneRollbackDrawFbo = 0;
            int standaloneRollbackReadFbo = 0;
            boolean reboundFrameGbuffer = false;
            int reboundPrevDrawFbo = 0;
            int reboundPrevReadFbo = 0;
            boolean changedProgram = false;
            boolean uploadedGbufferUniforms = false;
            boolean activatedRenderLevelLock = false;
            boolean prevWaterAttribActive = this.waterEntityAttribActive;

            boolean prevHasFrameStageFbo = hasSavedFrameStageFbo;
            int prevFrameStageDraw = savedFrameStageDrawFbo;
            int prevFrameStageRead = savedFrameStageReadFbo;
            try {
                boolean drawScoped = isEffectiveDrawScopedSwap();
                if (claimedStandalone) {
                    int snapFbo;
                    int snapReadFbo;
                    int snapProg;
                    boolean gotSnapVp;
                    if (this.fastHostStateRestore
                            && (this.renderLevelFboLocked || this.hasTrackedBoundFbo
                                    || this.hasRenderLevelSavedFbo || this.hasWarmFrameSnapshot)) {
                        if (this.renderLevelFboLocked && this.renderLevelFboBoundByLock && this.gbufferFbo > 0) {
                            snapFbo = this.gbufferFbo;
                            snapReadFbo = this.gbufferFbo;
                        } else if (this.hasTrackedBoundFbo) {
                            snapFbo = this.trackedDrawFbo;
                            snapReadFbo = this.trackedReadFbo;
                        } else if (this.hasRenderLevelSavedFbo) {
                            snapFbo = this.renderLevelSavedDrawFbo;
                            snapReadFbo = this.renderLevelSavedReadFbo;
                        } else {
                            snapFbo = this.warmFrameDrawFbo;
                            snapReadFbo = this.warmFrameReadFbo;
                        }
                        snapProg = this.currentProgram >= 0 ? this.currentProgram : 0;
                        if (viewportWidth > 0 && viewportHeight > 0) {
                            scratchStageViewport[0] = 0;
                            scratchStageViewport[1] = 0;
                            scratchStageViewport[2] = viewportWidth;
                            scratchStageViewport[3] = viewportHeight;
                            gotSnapVp = true;
                        } else {
                            gotSnapVp = gl.getViewport(scratchStageViewport);
                        }
                    } else {
                        snapFbo = gl.getBoundFramebuffer();
                        snapReadFbo = gl.getBoundReadFramebuffer();
                        snapProg = gl.getBoundProgram();
                        gotSnapVp = gl.getViewport(scratchStageViewport);
                    }
                    standaloneRollbackDrawFbo = snapFbo;
                    standaloneRollbackReadFbo = snapReadFbo;
                    hasStandaloneRollbackFbo = true;
                    synchronized (lifecycleLock) {
                        if (!enabled) {
                            enteringScope = false;
                            if (!inFrame && !inShadowPass && currentStage == STAGE_NONE && frameThread == self) {
                                frameThread = null;
                                pendingDisableRestore = false;
                                clearDisabledPackState();
                            }
                            return 0;
                        }
                        if (renderLevelFboLockPending && gbufferFbo > 0 && !pendingDisableRestore) {
                            renderLevelFboLockPending = false;
                            renderLevelFboLocked = true;
                            renderLevelFboBoundByLock = true;
                            activatedRenderLevelLock = true;
                        }
                        savedStageFbo = renderLevelFboLocked && gbufferFbo > 0 ? gbufferFbo : snapFbo;
                        savedStageReadFbo = renderLevelFboLocked && gbufferFbo > 0 ? gbufferFbo : snapReadFbo;
                        savedStageProgram = snapProg;
                        hasSavedStageFbo = true;
                        hasSavedStageViewport = gotSnapVp;
                        if (gotSnapVp) {
                            System.arraycopy(scratchStageViewport, 0, savedStageViewport, 0, 4);
                        }
                        if (!renderLevelFboLocked) {
                            capturedMainFbo = snapFbo;
                        }
                        frameThread = self;
                        currentProgram = snapProg;
                        prevProgram = snapProg;
                        currentStage = stage;
                        enteringScope = false;
                        committedStandalone = true;
                    }
                    BridgeHook.attachIfListenerPresent(this);
                    if (activatedRenderLevelLock) {
                        BridgeHook.setRenderLevelLockState(this, false, true);
                    }
                    if (gbufferFbo > 0 && (gbufferFbo != snapFbo || gbufferFbo != snapReadFbo)) {
                        boundStandaloneFbo = true;
                        bindFramebufferInternal(GL_FRAMEBUFFER, gbufferFbo);
                    }
                } else {
                    synchronized (lifecycleLock) {
                        if (!enabled) {
                            return 0;
                        }
                        currentStage = stage;
                        if (!inShadowPass && renderLevelFboLockPending && gbufferFbo > 0 && !pendingDisableRestore
                                && !(stageProgramsFullyResolved && stagePrograms[stage] <= 0)) {
                            renderLevelFboLockPending = false;
                            renderLevelFboLocked = true;
                            renderLevelFboBoundByLock = true;
                            activatedRenderLevelLock = true;
                        }
                    }
                    BridgeHook.attachIfListenerPresent(this);
                    if (activatedRenderLevelLock) {
                        BridgeHook.setRenderLevelLockState(this, false, true);
                    }
                    if (wasStageNone) {
                        if (inShadowPass) {
                            savedStageProgram = savedShadowProgram;
                        } else if (inFrame) {
                            savedStageProgram = savedFrameProgram;
                            if (!renderLevelFboLocked) {
                                capturedMainFbo = savedFrameFbo;
                            }
                        }
                    }
                }
                int targetStageFbo = inShadowPass ? shadowFbo : resolveStageFbo(stage);
                if (!inShadowPass && targetStageFbo > 0 && (inFrame || !claimedStandalone || targetStageFbo != gbufferFbo)) {
                    int curDraw;
                    if (this.fastHostStateRestore && this.hasTrackedBoundFbo) {
                        curDraw = this.trackedDrawFbo;
                    } else if (this.fastHostStateRestore && this.stageFboBound && this.activeStageFbo > 0) {
                        curDraw = this.activeStageFbo;
                    } else {
                        curDraw = gl.getBoundFramebuffer();
                    }
                    if (curDraw != targetStageFbo) {
                        reboundPrevDrawFbo = curDraw;
                        reboundPrevReadFbo = (this.fastHostStateRestore && this.hasTrackedBoundFbo)
                                ? this.trackedReadFbo
                                : gl.getBoundReadFramebuffer();
                        if (!hasSavedFrameStageFbo && inFrame && (drawScoped || targetStageFbo != gbufferFbo)) {
                            savedFrameStageDrawFbo = renderLevelFboLocked && gbufferFbo > 0 ? gbufferFbo : reboundPrevDrawFbo;
                            savedFrameStageReadFbo = renderLevelFboLocked && gbufferFbo > 0 ? gbufferFbo : reboundPrevReadFbo;
                            hasSavedFrameStageFbo = true;
                        }
                        if (!renderLevelFboLocked && capturedMainFbo == 0 && curDraw != 0 && curDraw != gbufferFbo) {
                            capturedMainFbo = curDraw;
                        }
                        reboundFrameGbuffer = true;
                        if (hasSavedStageFbo) {
                            standaloneStageBoundFbo = true;
                        }
                        bindFramebufferInternal(GL_FRAMEBUFFER, targetStageFbo);
                    }
                }

                int resolvedStage = resolveStageId(stage);
                int prog = resolvedStage > STAGE_NONE ? stagePrograms[resolvedStage] : 0;
                if (prog > 0 && !drawScoped && prog != currentProgram) {
                    useProgramInternal(prog, false);
                    changedProgram = true;
                } else if (inShadowPass && stageProgramsFullyResolved && prog <= 0 && !drawScoped
                        && currentProgram != savedShadowProgram) {
                    useProgramInternal(savedShadowProgram, true);
                    changedProgram = true;
                }

                if (stage == STAGE_SHADOW_ENTITIES
                        || (prevStage != STAGE_NONE && prevStage != STAGE_SHADOW && prevStage != stage)) {
                    resetChunkOffset();
                }
                if (prevStage != STAGE_NONE && prevStage != STAGE_SHADOW && prevStage != stage) {
                    resetRenderStageOverride();
                }
                int targetLayerRenderStage = hasLayerRenderStage
                        ? nextLayerRenderStage
                        : ((prevStage == STAGE_NONE || prevStage == STAGE_SHADOW) ? this.layerRenderStage : -1);
                if (this.layerRenderStage != targetLayerRenderStage) {
                    this.layerRenderStage = targetLayerRenderStage;
                    if (this.renderStageOverride < 0) {
                        this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
                    }
                }
                if (prog > 0 && !drawScoped && isValidStage(stage)) {
                    uploadedGbufferUniforms = true;
                    uploadGbufferUniforms(prog, stage, resolvedStage);
                }

                boolean skipResolvedZero = stageProgramsFullyResolved && prog <= 0;
                int[] bufs = skipResolvedZero ? null : stageDrawBuffers[stage];
                if (!skipResolvedZero && bufs == null && resolvedStage > STAGE_NONE) {
                    bufs = stageDrawBuffers[resolvedStage];
                }
                if (bufs != null) {
                    drawBuffersInternal(bufs);
                    stageUsedCustomDrawBuffers = true;
                    if (!inShadowPass && gbufferFbo > 0 && targetStageFbo == gbufferFbo) {
                        gbufferUsedCustomDrawBuffers = true;
                    }
                } else if (!inShadowPass && gbufferFbo > 0 && targetStageFbo == gbufferFbo) {
                    if (gbufferUsedCustomDrawBuffers && defaultDrawBuffers != null) {
                        drawBuffersInternal(defaultDrawBuffers);
                        gbufferUsedCustomDrawBuffers = false;
                    } else if (defaultDrawBuffers == null
                            && probedGbufferDrawBuffers != null && probedGbufferDrawBuffers.length > 0) {
                        drawBuffersInternal(probedGbufferDrawBuffers);
                    }
                }

                int waterId = this.packWaterEntityId & 0xFFFF;
                boolean wantWaterAttrib = !skipResolvedZero
                        && waterId != 0
                        && (isTranslucentWaterStage(stage) || stage == STAGE_SHADOW_WATER);
                if (wantWaterAttrib) {
                    gl.vertexAttrib4f(ATTR_LOC_MC_ENTITY, (float) waterId, 0.0f, 0.0f, 0.0f);
                    waterEntityAttribActive = true;
                } else if (waterEntityAttribActive) {
                    gl.vertexAttrib4f(ATTR_LOC_MC_ENTITY, 0.0f, 0.0f, 0.0f, 0.0f);
                    waterEntityAttribActive = false;
                }

                int stageFbo = targetStageFbo > 0 ? targetStageFbo : 0;
                stageFboBound = (stageFbo > 0);
                if (drawScoped) {
                    if (wasStageNone) {
                        lastVanillaProgramKnown = false;
                        prevVanillaProgram = 0;
                    }
                    resetCapturedVanillaUniforms();
                    setIdentity4x4At(this.textureMatrices, 0);
                    drawUniformUploadedProgram = 0;
                    drawUniformDirtyMask = DIRTY_ALL;
                }
                lastUploadedAtlasProg = 0;
                boolean nextIntercept = prog > 0 || stageFbo > 0;
                synchronized (lifecycleLock) {
                    activeStageFbo = stageFbo;
                    activeStageProgram = prog;
                    activeStageResolved = resolvedStage;
                    uniformsReappliedProgram = 0;
                    if (enabled && !pendingDisableRestore) {
                        interceptActive = nextIntercept;
                    } else {
                        interceptActive = false;
                        nextIntercept = false;
                        if (inFrame || inShadowPass || currentStage != STAGE_NONE) {
                            pendingDisableRestore = true;
                        }
                    }
                }
                if (!inShadowPass && isGbufferStage(stage) && nextIntercept) {
                    gbufferPhasesRun++;
                }

                if (!inShadowPass && isOpaqueGbufferStage(stage) && (prog > 0 || !stageProgramsFullyResolved)) {
                    sawOpaqueStageThisFrame = true;
                }
                return prog;
            } catch (Throwable t) {
                interceptActive = false;
                if (t instanceof VirtualMachineError) {
                    synchronized (lifecycleLock) {
                        currentStage = prevStage;
                    }
                    throw (VirtualMachineError) t;
                }
                if (!prevWaterAttribActive && waterEntityAttribActive) {
                    restoreWaterEntityAttribIfNeeded("beginStage", t);
                }
                if (this.renderStageOverride != prevRenderStageOverride
                        || this.layerRenderStage != prevLayerRenderStage) {
                    this.renderStageOverride = prevRenderStageOverride;
                    this.layerRenderStage = prevLayerRenderStage;
                    this.drawUniformDirtyMask |= DIRTY_RENDER_STAGE;
                }
                stageUsedCustomDrawBuffers = prevStageCustomBufs;
                gbufferUsedCustomDrawBuffers = prevGbufferCustomBufs;
                hasSavedFrameStageFbo = prevHasFrameStageFbo;
                savedFrameStageDrawFbo = prevFrameStageDraw;
                savedFrameStageReadFbo = prevFrameStageRead;
                if (wasStageNone) {
                    savedStageProgram = prevSavedStageProgram;
                }
                int restoreProg = prevProgram >= 0 ? prevProgram : savedStageProgram;
                if (changedProgram || (!isEffectiveDrawScopedSwap() && currentProgram != restoreProg)) {
                    try {
                        useProgramInternal(restoreProg, true);
                    } catch (Throwable rt) {
                        recordRestoreFailure("beginStage.useProgram", t, rt);
                    }
                }
                if (uploadedGbufferUniforms && !changedProgram && !isEffectiveDrawScopedSwap()
                        && prevProgram > 0 && currentProgram == prevProgram
                        && isValidStage(prevStage) && prevActiveProg == prevProgram) {
                    try {
                        uploadRenderStageIfDirty(prevProgram, prevStage);
                    } catch (Throwable rt) {
                        if (rt instanceof VirtualMachineError) {
                            throw (VirtualMachineError) rt;
                        }
                        if (rt != t) {
                            t.addSuppressed(rt);
                        }
                        recordRestoreFailure("beginStage.renderStage", t, rt);
                    }
                }
                if (reboundFrameGbuffer) {
                    restoreReadDrawFramebuffers("beginStage.frameFbo", reboundPrevReadFbo, reboundPrevDrawFbo, t);
                }
                boolean clearedStandaloneStage = false;
                if (!inShadowPass && !inFrame && wasStageNone && hasSavedStageFbo) {
                    if (boundStandaloneFbo) {
                        int rbRead = hasStandaloneRollbackFbo ? standaloneRollbackReadFbo : savedStageReadFbo;
                        int rbDraw = hasStandaloneRollbackFbo ? standaloneRollbackDrawFbo : savedStageFbo;
                        restoreReadDrawFramebuffers("beginStage", rbRead, rbDraw, t);
                    }
                    hasSavedStageFbo = false;
                    standaloneStageBoundFbo = false;
                    hasSavedStageViewport = false;
                    clearedStandaloneStage = true;
                }
                stageFboBound = prevStageFboBound;
                boolean rearmedRenderLevelPending = false;
                synchronized (lifecycleLock) {
                    activeStageFbo = prevActiveFbo;
                    activeStageProgram = prevActiveProg;
                    activeStageResolved = prevActiveResolved;
                    uniformsReappliedProgram = 0;
                    currentStage = prevStage;
                    if (activatedRenderLevelLock) {
                        renderLevelFboLocked = false;
                        renderLevelFboBoundByLock = false;
                        renderLevelFboLockPending = hasRenderLevelSavedFbo && enabled && !pendingDisableRestore;
                        rearmedRenderLevelPending = renderLevelFboLockPending;
                    }
                    if (clearedStandaloneStage) {
                        capturedMainFbo = (renderLevelFboLocked || renderLevelFboLockPending) ? prevCapturedMainFbo : 0;
                    }
                    if (!inShadowPass && !inFrame && !hasRenderLevelSavedFbo
                            && prevStage == STAGE_NONE && frameThread == self) {
                        frameThread = null;
                        pendingDisableRestore = false;
                    }
                    interceptActive = enabled && !pendingDisableRestore
                            && prevIntercept && (prevActiveFbo > 0 || prevActiveProg > 0);
                }
                if (activatedRenderLevelLock) {
                    BridgeHook.setRenderLevelLockState(this, rearmedRenderLevelPending, false);
                }
                rethrowIfPresent(t);
                return 0;
            }
        } finally {
            bypassDepth--;
            if (claimedStandalone && !committedStandalone) {
                boolean detachNow = false;
                synchronized (lifecycleLock) {
                    if (enteringScope && !inFrame && !inShadowPass && currentStage == STAGE_NONE && frameThread == self) {
                        enteringScope = false;
                        pendingDisableRestore = false;
                        frameThread = null;
                        detachNow = !enabled;
                        if (detachNow) {
                            clearDisabledPackState();
                        }
                    }
                }
                if (detachNow && this.bridgeHook != null) {
                    BridgeHook.detach(this);
                }
            }
        }
    }

    /**
     * Exits the active stage and restores the program that was active before the
     * stage began (or the root {@link #STAGE_SHADOW} program when leaving a shadow
     * sub-stage). Does not exit an active shadow pass.
     */
    public void endStage() {
        if (currentStage == STAGE_NONE) {
            resetRenderStages();
            return;
        }
        synchronized (lifecycleLock) {
            if ((!enabled && !pendingDisableRestore) || currentStage == STAGE_NONE) {
                return;
            }
        }
        boolean enteredGbufferCleanup = false;
        boolean clearStandaloneOwner = false;
        Throwable firstError = null;
        bypassDepth++;
        try {
            if (inShadowPass) {
                if (currentStage == STAGE_SHADOW) {
                    firstError = restoreWaterEntityAttribIfNeeded("endStage.shadowRoot", firstError);
                    resetRenderStages();
                    if (!isEffectiveDrawScopedSwap() && activeStageProgram > 0
                            && currentProgram == activeStageProgram) {
                        uploadRenderStageIfDirty(activeStageProgram, STAGE_SHADOW);
                    }
                    rethrowIfPresent(firstError);
                    return;
                }
                int shadowRoot = resolveProgramId(STAGE_SHADOW, stagePrograms);
                int targetProg = shadowRoot > 0 ? shadowRoot : savedShadowProgram;
                try {
                    firstError = restoreWaterEntityAttribIfNeeded("endStage.shadow", firstError);
                    firstError = restoreDrawSwappedIfNeeded("endStage.shadow", firstError);
                    resetChunkOffset();
                    resetRenderStages();
                    if (!isEffectiveDrawScopedSwap()) {
                        if (targetProg != currentProgram) {
                            useProgramInternal(targetProg, true);
                        } else {
                            clearCachedProgramIfNeeded(this.managedGlStateSync, -1, targetProg);
                        }
                        if (shadowRoot > 0 && currentProgram == shadowRoot) {
                            uploadChunkOffsetIfPresent(shadowRoot);
                            uploadRenderStageIfDirty(shadowRoot, STAGE_SHADOW);
                        }
                    }
                } finally {
                    resetRenderStages();
                    drawUniformUploadedProgram = 0;
                    synchronized (lifecycleLock) {
                        currentStage = STAGE_SHADOW;
                        activeStageFbo = shadowFbo;
                        activeStageProgram = shadowRoot;
                        activeStageResolved = shadowRoot > 0 ? STAGE_SHADOW : STAGE_NONE;
                        uniformsReappliedProgram = 0;
                        interceptActive = enabled && !pendingDisableRestore && (shadowRoot > 0 || shadowFbo > 0);
                    }
                }
                rethrowIfPresent(firstError);
                return;
            }
            int closingStage = currentStage;
            int closingProg = activeStageProgram;
            if (enabled && !pendingDisableRestore
                    && closingStage == STAGE_GBUFFERS_SKYBASIC
                    && !skyVoidDrawnThisFrame
                    && !isEffectiveDrawScopedSwap()
                    && closingProg > 0
                    && currentProgram == closingProg) {
                drawSkyVoidSkirtIfNeeded(closingProg);
            }
            enteredGbufferCleanup = true;
            synchronized (lifecycleLock) {
                interceptActive = false;
                activeStageProgram = 0;
                activeStageFbo = 0;
                activeStageResolved = STAGE_NONE;
                uniformsReappliedProgram = 0;
            }
            boolean restoredDefaultDrawBufs = false;
            try {
                firstError = restoreWaterEntityAttribIfNeeded("endStage", firstError);
                firstError = restoreDrawSwappedIfNeeded("endStage", firstError);
                if (!isEffectiveDrawScopedSwap()) {
                    if (savedStageProgram != currentProgram) {
                        try {
                            useProgramInternal(savedStageProgram, true);
                        } catch (Throwable t) {
                            firstError = recordRestoreFailure("endStage.useProgram", firstError, t);
                        }
                    } else {
                        clearCachedProgramIfNeeded(this.managedGlStateSync, -1, savedStageProgram);
                    }
                }
                if (inFrame && gbufferUsedCustomDrawBuffers && defaultDrawBuffers != null
                        && gbufferFbo > 0
                        && ((stageFboBound && activeStageFbo == gbufferFbo)
                                || (this.fastHostStateRestore && this.hasTrackedBoundFbo
                                        ? this.trackedDrawFbo == gbufferFbo
                                        : gl.getBoundFramebuffer() == gbufferFbo))) {
                    try {
                        drawBuffersInternal(defaultDrawBuffers);
                        restoredDefaultDrawBufs = true;
                        gbufferUsedCustomDrawBuffers = false;
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endStage.drawBuffers", firstError, t);
                    }
                }
                if (hasSavedStageFbo && gbufferFbo > 0 && hasSavedStageViewport) {
                    try {
                        viewportInternal(
                                savedStageViewport[0],
                                savedStageViewport[1],
                                savedStageViewport[2],
                                savedStageViewport[3]);
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endStage.viewport", firstError, t);
                    }
                }
            } finally {
                if (hasSavedStageFbo) {
                    clearStandaloneOwner = true;
                    if (gbufferFbo > 0 || standaloneStageBoundFbo) {
                        firstError = restoreReadDrawFramebuffers(
                                "endStage", savedStageReadFbo, savedStageFbo, firstError);
                    }
                    hasSavedStageFbo = false;
                    standaloneStageBoundFbo = false;
                    hasSavedStageViewport = false;
                    if (!renderLevelFboLocked) {
                        capturedMainFbo = 0;
                    }
                } else if (hasSavedFrameStageFbo) {
                    firstError = restoreReadDrawFramebuffers(
                            "endStage.frameStageFbo", savedFrameStageReadFbo, savedFrameStageDrawFbo, firstError);
                    hasSavedFrameStageFbo = false;
                    savedFrameStageDrawFbo = 0;
                    savedFrameStageReadFbo = 0;
                }
                if (!restoredDefaultDrawBufs && inFrame && gbufferUsedCustomDrawBuffers
                        && defaultDrawBuffers != null && gbufferFbo > 0
                        && (this.fastHostStateRestore && this.hasTrackedBoundFbo
                                ? this.trackedDrawFbo == gbufferFbo
                                : gl.getBoundFramebuffer() == gbufferFbo)) {
                    try {
                        drawBuffersInternal(defaultDrawBuffers);
                        gbufferUsedCustomDrawBuffers = false;
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endStage.drawBuffers", firstError, t);
                    }
                }
                if (!inFrame && !renderLevelFboLocked) {
                    this.hasTrackedBoundFbo = false;
                }
                clearTransientGlCache();
                stageFboBound = false;
                resetChunkOffset();
                resetRenderStages();
                drawUniformUploadedProgram = 0;
                stageUsedCustomDrawBuffers = false;
                interceptActive = false;
            }
        } finally {
            bypassDepth--;
            if (enteredGbufferCleanup) {
                boolean detachNow = false;
                synchronized (lifecycleLock) {
                    if (clearStandaloneOwner && !inFrame && !inShadowPass
                            && !renderLevelFboLocked && !renderLevelFboLockPending && !hasRenderLevelSavedFbo) {
                        frameThread = null;
                        pendingDisableRestore = false;
                        detachNow = !enabled;
                        if (detachNow) {
                            clearDisabledPackState();
                        }
                    }
                    currentStage = STAGE_NONE;
                }
                if (detachNow && this.bridgeHook != null) {
                    BridgeHook.detach(this);
                }
            }
        }
        rethrowIfPresent(firstError);
    }

    /**
     * Ends the active shader frame, closing any unclosed shadow pass or stage,
     * restoring the original host framebuffer, program, and viewport, and
     * rotating current matrices and camera position into previous-frame slots.
     */
    public void endFrame() {
        if (!inFrame) {
            resetRenderStages();
            return;
        }
        synchronized (lifecycleLock) {
            if ((!enabled && !pendingDisableRestore) || !inFrame) {
                return;
            }
        }
        interceptActive = false;
        activeStageProgram = 0;
        activeStageFbo = 0;
        activeStageResolved = STAGE_NONE;
        uniformsReappliedProgram = 0;
        Throwable firstError = null;
        bypassDepth++;
        try {
            try {
                if (inShadowPass) {
                    try {
                        endShadowPass();
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endFrame.endShadowPass", firstError, t);
                    }
                }
                if (currentStage != STAGE_NONE) {
                    try {
                        endStage();
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endFrame.endStage", firstError, t);
                    }
                }
                if (renderLevelFboLockPending || renderLevelFboLocked || hasRenderLevelSavedFbo) {
                    try {
                        endRenderLevel();
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endFrame.endRenderLevel", firstError, t);
                    }
                }
                firstError = restoreWaterEntityAttribIfNeeded("endFrame", firstError);
                firstError = restoreDrawSwappedIfNeeded("endFrame", firstError);
                if (!isEffectiveDrawScopedSwap()) {
                    if (savedFrameProgram != currentProgram || !this.fastHostStateRestore) {
                        try {
                            useProgramInternal(savedFrameProgram, true);
                        } catch (Throwable t) {
                            firstError = recordRestoreFailure("endFrame.useProgram", firstError, t);
                        }
                    } else {
                        clearCachedProgramIfNeeded(this.managedGlStateSync, -1, savedFrameProgram);
                    }
                }
                if (hasSavedFrameViewport) {
                    try {
                        viewportInternal(
                                savedFrameViewport[0],
                                savedFrameViewport[1],
                                savedFrameViewport[2],
                                savedFrameViewport[3]);
                    } catch (Throwable t) {
                        firstError = recordRestoreFailure("endFrame.viewport", firstError, t);
                    }
                }
            } finally {
                if (gbufferFbo > 0 || activeGbufferFbo != savedFrameFbo || activeGbufferFbo != savedFrameReadFbo) {
                    firstError = restoreReadDrawFramebuffers(
                            "endFrame", savedFrameReadFbo, savedFrameFbo, firstError);
                }
                uniforms.rotatePrevious();
            }
        } finally {
            currentStage = STAGE_NONE;
            inShadowPass = false;
            activeGbufferFbo = 0;
            hasSavedFrameViewport = false;
            hasSavedStageFbo = false;
            standaloneStageBoundFbo = false;
            hasSavedStageViewport = false;
            stageUsedCustomDrawBuffers = false;
            gbufferUsedCustomDrawBuffers = false;
            resetChunkOffset();
            resetRenderStages();
            Arrays.fill(cachedLastRenderStage, -1);
            capturedMainFbo = 0;
            prevShadowCapturedMainFbo = 0;
            hasPrevShadowCapturedMainFbo = false;
            interceptActive = false;
            activeStageProgram = 0;
            activeStageFbo = 0;
            activeStageResolved = STAGE_NONE;
            stageFboBound = false;
            this.hasTrackedBoundFbo = false;
            clearTransientGlCache();
            hasSavedFrameStageFbo = false;
            savedFrameStageDrawFbo = 0;
            savedFrameStageReadFbo = 0;
            drawUniformUploadedProgram = 0;
            uniformsReappliedProgram = 0;
            bypassDepth--;
            boolean detachNow = false;
            synchronized (lifecycleLock) {
                pendingDisableRestore = false;
                frameThread = null;
                enteringScope = false;
                inFrame = false;
                detachNow = !enabled;
                if (detachNow) {
                    clearDisabledPackState();
                }
            }
            if (detachNow && this.bridgeHook != null) {
                BridgeHook.detach(this);
            }
        }
        rethrowIfPresent(firstError);
    }

    private int resolveDepthtex1TargetFbo() {
        if (depthtex1Fbo > 0) {
            return depthtex1Fbo;
        }
        int tex = depthtex1Tex;
        if (tex <= 0 || depthScratchFboFailed) {
            return 0;
        }
        if (ownedDepthScratchFbo > 0 && ownedDepthScratchAttachedTex == tex) {
            return ownedDepthScratchFbo;
        }
        bypassDepth++;
        try {
            int prevRead = gl.getBoundReadFramebuffer();
            int prevDraw = gl.getBoundFramebuffer();
            boolean createdNew = false;
            int fbo = ownedDepthScratchFbo;
            try {
                if (fbo <= 0) {
                    fbo = gl.genFramebuffer();
                    if (fbo <= 0) {
                        depthScratchFboFailed = true;
                        logWarn(diag, "GBUFFER_SCRATCH_FBO_UNAVAILABLE",
                                "Could not allocate scratch FBO for depthtex1 texture " + tex);
                        return 0;
                    }
                    createdNew = true;
                    ownedDepthScratchFbo = fbo;
                }
                bindFramebufferInternal(GL_FRAMEBUFFER, fbo);
                gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, tex, 0);
                gl.drawBuffers(null);
                ownedDepthScratchAttachedTex = tex;
                return fbo;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                depthScratchFboFailed = true;
                if (createdNew && fbo > 0) {
                    ownedDepthScratchFbo = 0;
                    ownedDepthScratchAttachedTex = 0;
                    try {
                        gl.deleteFramebuffer(fbo);
                    } catch (Throwable dt) {
                        if (dt instanceof VirtualMachineError) {
                            throw (VirtualMachineError) dt;
                        }
                        logWarn(diag, "GBUFFER_SCRATCH_FBO_DELETE_FAILED",
                                "deleteFramebuffer(" + fbo + ") cleanup failed: " + dt);
                    }
                }
                logWarn(diag, "GBUFFER_SCRATCH_FBO_FAILED",
                        "Failed configuring scratch FBO for depthtex1 texture " + tex + ": " + t);
                return 0;
            } finally {
                rethrowIfPresent(restoreReadDrawFramebuffers(
                        "resolveDepthtex1TargetFbo", prevRead, prevDraw, null));
            }
        } finally {
            bypassDepth--;
        }
    }

    private static boolean drawBuffersEqual(int[] a, int[] b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    private void drawBuffersInternal(int[] bufs) {
        if (this.fastHostStateRestore && this.hasTrackedBoundFbo
                && this.trackedDrawBuffersFbo == this.trackedDrawFbo
                && drawBuffersEqual(this.trackedDrawBuffers, bufs)) {
            return;
        }
        gl.drawBuffers(bufs);
        if (this.hasTrackedBoundFbo) {
            this.trackedDrawBuffersFbo = this.trackedDrawFbo;
            this.trackedDrawBuffers = bufs;
        } else {
            this.trackedDrawBuffersFbo = -1;
            this.trackedDrawBuffers = null;
        }
    }

    private void viewportInternal(int x, int y, int w, int h) {
        if (this.fastHostStateRestore && this.hasTrackedViewport
                && this.trackedVpX == x && this.trackedVpY == y
                && this.trackedVpW == w && this.trackedVpH == h) {
            return;
        }
        gl.viewport(x, y, w, h);
        this.hasTrackedViewport = true;
        this.trackedVpX = x;
        this.trackedVpY = y;
        this.trackedVpW = w;
        this.trackedVpH = h;
    }

    static void blitDepthWithRestoreHint(
            GlCallbacks targetGl,
            int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight,
            int restoreReadFbo, int restoreDrawFbo) {
        if (restoreReadFbo < 0 || restoreDrawFbo < 0) {
            targetGl.blitDepth(srcFbo, dstFbo, srcWidth, srcHeight, dstWidth, dstHeight);
            return;
        }
        Thread self = Thread.currentThread();
        Thread prevThread = blitRestoreHintThread;
        int prevRead = blitRestoreHintRead;
        int prevDraw = blitRestoreHintDraw;
        blitRestoreHintRead = restoreReadFbo;
        blitRestoreHintDraw = restoreDrawFbo;
        blitRestoreHintThread = self;
        try {
            targetGl.blitDepth(srcFbo, dstFbo, srcWidth, srcHeight, dstWidth, dstHeight);
        } finally {
            blitRestoreHintThread = prevThread;
            blitRestoreHintRead = prevRead;
            blitRestoreHintDraw = prevDraw;
        }
    }

    static boolean hasBlitRestoreHint() {
        return blitRestoreHintThread == Thread.currentThread()
                && blitRestoreHintRead >= 0
                && blitRestoreHintDraw >= 0;
    }

    private void bindFramebufferInternal(int target, int framebuffer) {
        if (this.fastHostStateRestore && this.hasTrackedBoundFbo) {
            if (target == GL_FRAMEBUFFER
                    && this.trackedDrawFbo == framebuffer
                    && this.trackedReadFbo == framebuffer) {
                return;
            }
            if (target == GL_DRAW_FRAMEBUFFER && this.trackedDrawFbo == framebuffer) {
                return;
            }
            if (target == GL_READ_FRAMEBUFFER && this.trackedReadFbo == framebuffer) {
                return;
            }
        }
        gl.bindFramebuffer(target, framebuffer);
        updateTrackedFbo(target, framebuffer);
        ManagedGlStateSync sync = this.managedGlStateSync;
        if (sync != null) {
            sync.bindFramebuffer(target, framebuffer);
        }
    }

    private void useProgramInternal(int program, boolean forceInvalidateCache) {
        int prev = currentProgram;
        gl.useProgram(program);
        currentProgram = program;
        ManagedGlStateSync sync = this.managedGlStateSync;
        if (sync != null) {
            sync.useProgram(program);
            clearCachedProgramIfNeeded(sync, forceInvalidateCache ? -1 : prev, program);
        }
    }

    private Throwable restoreReadDrawFramebuffers(String site, int readFbo, int drawFbo, Throwable firstError) {
        Throwable err = firstError;
        if (this.fastHostStateRestore && readFbo == drawFbo) {
            try {
                bindFramebufferInternal(GL_FRAMEBUFFER, drawFbo);
            } catch (Throwable t) {
                err = recordRestoreFailure(site + ".bindFramebuffer", err, t);
            }
            return err;
        }
        try {
            bindFramebufferInternal(GL_READ_FRAMEBUFFER, readFbo);
        } catch (Throwable t) {
            err = recordRestoreFailure(site + ".bindReadFramebuffer", err, t);
        } finally {
            try {
                bindFramebufferInternal(GL_DRAW_FRAMEBUFFER, drawFbo);
            } catch (Throwable t) {
                err = recordRestoreFailure(site + ".bindDrawFramebuffer", err, t);
            }
        }
        return err;
    }

    private Throwable recordRestoreFailure(String site, Throwable firstError, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        logWarn(diag, "GBUFFER_RESTORE_FAILED", site + " failed: " + t);
        return firstError != null ? firstError : t;
    }

    private static void rethrowIfPresent(Throwable t) {
        if (t == null) {
            return;
        }
        if (t instanceof Error) {
            throw (Error) t;
        }
        if (t instanceof RuntimeException) {
            throw (RuntimeException) t;
        }
        throw new IllegalStateException("Unexpected GL callback failure", t);
    }

    // -----------------------------------------------------------------------
    // 4x4 column-major matrix math
    // -----------------------------------------------------------------------

    /** Returns {@code true} when {@code m[0..15]} equals the exact 4x4 identity matrix (within {@code 1e-6}). */
    public static boolean isIdentity4x4(float[] m) {
        if (m == null || m.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            float expected = (i % 5 == 0) ? 1.0f : 0.0f;
            float v = m[i];
            if (!Float.isFinite(v) || Math.abs(v - expected) > 1.0e-6f) {
                return false;
            }
        }
        return true;
    }

    /** Writes the 4x4 identity matrix into column-major {@code dst[0..15]}. */
    public static void setIdentity4x4(float[] dst) {
        validateMatrix(dst, "dst");
        setIdentity4x4At(dst, 0);
    }

    /**
     * Writes the vanilla Minecraft {@code LightTexture} column-major 4x4 texture
     * matrix into {@code out16[offset .. offset + 15]}.
     *
     * <p>Scales X and Y by {@code 1/256} and adds a {@code +1/32} half-texel bias
     * so integer lightmap coordinates in {@code [0, 240]} map to the exact texel
     * centers of the 16x16 lightmap ({@code (0, 0) -> (0.03125, 0.03125)} and
     * {@code (240, 240) -> (0.96875, 0.96875)}), matching vanilla Minecraft
     * 1.7.10, 1.21.1, and 26.1.2.
     */
    public static void computeVanillaLightmapTextureMatrix(float[] out16, int offset) {
        if (out16 == null) {
            throw new IllegalArgumentException("out16 must not be null");
        }
        if (offset < 0 || offset > out16.length - 16) {
            throw new IllegalArgumentException(
                    "out16 slice [" + offset + ", " + offset + "+16) exceeds length " + out16.length);
        }
        Arrays.fill(out16, offset, offset + 16, 0.0f);
        out16[offset] = 1.0f / 256.0f;
        out16[offset + 5] = 1.0f / 256.0f;
        out16[offset + 10] = 1.0f;
        out16[offset + 12] = 1.0f / 32.0f;
        out16[offset + 13] = 1.0f / 32.0f;
        out16[offset + 15] = 1.0f;
    }

    private static void setIdentity4x4At(float[] dst, int offset) {
        Arrays.fill(dst, offset, offset + 16, 0.0f);
        dst[offset] = 1.0f;
        dst[offset + 5] = 1.0f;
        dst[offset + 10] = 1.0f;
        dst[offset + 15] = 1.0f;
    }

    private Throwable restoreDrawSwappedIfNeeded(String site, Throwable firstError) {
        if (!drawSwapped) {
            return firstError;
        }
        Throwable err = firstError;
        try {
            int restore = savedDrawVanillaProgram;
            if (currentProgram != restore) {
                useProgramInternal(restore, false);
            }
        } catch (Throwable t) {
            err = recordRestoreFailure(site + ".restoreDrawProgram", err, t);
        } finally {
            drawSwapped = false;
            BridgeHook.setDrawSwapped(false);
        }
        return err;
    }

    private Throwable restoreWaterEntityAttribIfNeeded(String site, Throwable firstError) {
        if (!waterEntityAttribActive) {
            return firstError;
        }
        Throwable err = firstError;
        try {
            gl.vertexAttrib4f(ATTR_LOC_MC_ENTITY, 0.0f, 0.0f, 0.0f, 0.0f);
        } catch (Throwable t) {
            err = recordRestoreFailure(site + ".vertexAttrib4f", err, t);
        } finally {
            waterEntityAttribActive = false;
        }
        return err;
    }

    private void syncRenderDistanceFromBridgeFrameView() {
        ByteBuffer fv = BridgeHook.frameView();
        if (fv == null) {
            return;
        }
        int off = (int) HostAbi.HF_RENDER_DISTANCE;
        if (fv.capacity() < off + 4) {
            return;
        }
        float rd = fv.order() == ByteOrder.LITTLE_ENDIAN
                ? fv.getFloat(off)
                : Float.intBitsToFloat(Integer.reverseBytes(fv.getInt(off)));
        this.uniforms.setRenderDistanceBlocks(rd);
    }

    private GlCallbacks resolveExtendedGl() {
        if (gl.hasExtendedGlOps()) {
            return gl;
        }
        Lwjgl3GlCallbacks l3 = Lwjgl3GlCallbacks.lastBound;
        if (l3 != null && l3.hasExtendedGlOps() && gl.getClass().getEnclosingClass() == HostCoreRuntime.class) {
            return l3;
        }
        return null;
    }

    private GlCallbacks resolveAuxGl() {
        return gl;
    }

    private static int readActiveTextureUnit(GlCallbacks cb) {
        int raw = cb.getGlInteger(GL_ACTIVE_TEXTURE);
        return raw >= GL_TEXTURE0 ? raw : GL_TEXTURE0;
    }

    private void uploadRgba8Texel1x1(GlCallbacks aux, byte r, byte g, byte b, byte a) {
        ByteBuffer buf = this.scratchTexel4;
        if (buf == null) {
            buf = ByteBuffer.allocateDirect(4);
            this.scratchTexel4 = buf;
        }
        buf.clear();
        buf.put(r).put(g).put(b).put(a).flip();
        aux.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        aux.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        aux.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        aux.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        aux.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        aux.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
    }

    private GlCallbacks ensureDefaultPbrTextures() {
        if (this.ownedDefaultNormalTex > 0 && this.ownedDefaultSpecularTex > 0) {
            return this.ownedDefaultPbrTexGl != null ? this.ownedDefaultPbrTexGl : resolveAuxGl();
        }
        if (this.defaultPbrTexFailed) {
            return null;
        }
        GlCallbacks aux = resolveAuxGl();
        int prevActive = readActiveTextureUnit(aux);
        int normalTex = 0;
        int specularTex = 0;
        boolean switched = false;
        int prevPbo = 0;
        int prevRowLen = 0;
        int prevSkipRows = 0;
        int prevSkipPixels = 0;
        int prevAlign = 4;
        boolean changedPbo = false;
        boolean changedUnpack = false;
        try {
            normalTex = aux.genTexture();
            if (normalTex <= 0) {
                this.defaultPbrTexFailed = true;
                return null;
            }
            prevPbo = Math.max(0, aux.getGlInteger(GL_PIXEL_UNPACK_BUFFER_BINDING));
            prevRowLen = Math.max(0, aux.getGlInteger(GL_UNPACK_ROW_LENGTH));
            prevSkipRows = Math.max(0, aux.getGlInteger(GL_UNPACK_SKIP_ROWS));
            prevSkipPixels = Math.max(0, aux.getGlInteger(GL_UNPACK_SKIP_PIXELS));
            int rawAlign = aux.getGlInteger(GL_UNPACK_ALIGNMENT);
            prevAlign = (rawAlign == 1 || rawAlign == 2 || rawAlign == 4 || rawAlign == 8) ? rawAlign : 4;
            if (prevPbo > 0) {
                changedPbo = true;
                aux.bindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                int curPbo = Math.max(0, aux.getGlInteger(GL_PIXEL_UNPACK_BUFFER_BINDING));
                if (curPbo != 0) {
                    this.defaultPbrTexFailed = true;
                    safeDeleteTexture(aux, normalTex);
                    logWarn(diag, "GBUFFER_DEFAULT_PBR_TEX_FAILED",
                            "Unable to unbind GL_PIXEL_UNPACK_BUFFER (" + curPbo
                                    + ") before default PBR fallback upload");
                    return null;
                }
            }
            changedUnpack = true;
            aux.pixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            aux.pixelStorei(GL_UNPACK_SKIP_ROWS, 0);
            aux.pixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
            aux.pixelStorei(GL_UNPACK_ALIGNMENT, 1);

            aux.activeTexture(GL_TEXTURE0 + DEFAULT_NORMAL_TEX_UNIT);
            switched = true;
            aux.bindTexture2D(normalTex);
            uploadRgba8Texel1x1(aux, (byte) 128, (byte) 128, (byte) 255, (byte) 255);

            specularTex = aux.genTexture();
            if (specularTex <= 0) {
                this.defaultPbrTexFailed = true;
                safeDeleteTexture(aux, normalTex);
                return null;
            }
            aux.activeTexture(GL_TEXTURE0 + DEFAULT_SPECULAR_TEX_UNIT);
            aux.bindTexture2D(specularTex);
            uploadRgba8Texel1x1(aux, (byte) 0, (byte) 0, (byte) 0, (byte) 0);

            this.ownedDefaultNormalTex = normalTex;
            this.ownedDefaultSpecularTex = specularTex;
            this.ownedDefaultPbrTexGl = aux;
            return aux;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            this.defaultPbrTexFailed = true;
            safeDeleteTexture(aux, specularTex);
            safeDeleteTexture(aux, normalTex);
            logWarn(diag, "GBUFFER_DEFAULT_PBR_TEX_FAILED",
                    "Failed creating default 1x1 PBR fallback textures: " + t);
            return null;
        } finally {
            Throwable first = null;
            if (changedUnpack) {
                try {
                    aux.pixelStorei(GL_UNPACK_ALIGNMENT, prevAlign);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.unpackAlignment", first, t);
                }
                try {
                    aux.pixelStorei(GL_UNPACK_ROW_LENGTH, prevRowLen);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.unpackRowLength", first, t);
                }
                try {
                    aux.pixelStorei(GL_UNPACK_SKIP_ROWS, prevSkipRows);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.unpackSkipRows", first, t);
                }
                try {
                    aux.pixelStorei(GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.unpackSkipPixels", first, t);
                }
            }
            if (changedPbo) {
                try {
                    aux.bindBuffer(GL_PIXEL_UNPACK_BUFFER, prevPbo);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.unpackBuffer", first, t);
                }
            }
            if (switched) {
                try {
                    aux.activeTexture(prevActive);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureDefaultPbrTextures.activeTexture", first, t);
                }
            }
            if (first instanceof VirtualMachineError) {
                throw (VirtualMachineError) first;
            }
        }
    }

    private void safeDeleteTexture(GlCallbacks aux, int tex) {
        if (tex <= 0) {
            return;
        }
        try {
            aux.deleteTexture(tex);
        } catch (Throwable dt) {
            if (dt instanceof VirtualMachineError) {
                throw (VirtualMachineError) dt;
            }
            logWarn(diag, "GBUFFER_DEFAULT_PBR_TEX_DELETE_FAILED",
                    "deleteTexture(" + tex + ") failed: " + dt);
        }
    }

    private void bindDefaultPbrSamplersIfPresent(int baseSlot, int stage) {
        if (!isGbufferStage(stage)) {
            return;
        }
        int locNormals = this.cachedLocNormals[baseSlot];
        int locSpecular = this.cachedLocSpecular[baseSlot];
        if (locNormals < 0 && locSpecular < 0) {
            return;
        }
        GlCallbacks aux = ensureDefaultPbrTextures();
        if (aux == null) {
            return;
        }
        int prevActive = readActiveTextureUnit(aux);
        boolean switched = false;
        try {
            if (locNormals >= 0 && this.ownedDefaultNormalTex > 0) {
                aux.activeTexture(GL_TEXTURE0 + DEFAULT_NORMAL_TEX_UNIT);
                switched = true;
                aux.bindTexture2D(this.ownedDefaultNormalTex);
                gl.uniform1i(locNormals, DEFAULT_NORMAL_TEX_UNIT);
            }
            if (locSpecular >= 0 && this.ownedDefaultSpecularTex > 0) {
                aux.activeTexture(GL_TEXTURE0 + DEFAULT_SPECULAR_TEX_UNIT);
                switched = true;
                aux.bindTexture2D(this.ownedDefaultSpecularTex);
                gl.uniform1i(locSpecular, DEFAULT_SPECULAR_TEX_UNIT);
            }
        } finally {
            if (switched) {
                aux.activeTexture(prevActive);
            }
        }
    }

    private static boolean isSingleAtlasStage(int stage) {
        return stage == STAGE_GBUFFERS_TERRAIN
                || stage == STAGE_GBUFFERS_WATER
                || stage == STAGE_SHADOW
                || stage == STAGE_SHADOW_SOLID
                || stage == STAGE_SHADOW_CUTOUT
                || stage == STAGE_SHADOW_WATER;
    }

    private void uploadAtlasSizeIfPresent(int program, int baseSlot, int stage, boolean useCapturedUnit) {
        if (!isValidStage(stage)) {
            return;
        }
        int locAtlas = this.cachedLocAtlasSize[baseSlot];
        if (locAtlas < 0) {
            return;
        }
        if (this.fastHostStateRestore && this.lastUploadedAtlasProg == program && isSingleAtlasStage(stage)) {
            return;
        }
        flushPendingTextureDimInvalidation();
        GlCallbacks aux = resolveAuxGl();
        int u0 = (useCapturedUnit && this.capturedSampler0Unit >= 0) ? this.capturedSampler0Unit : 0;
        int targetUnit = GL_TEXTURE0 + u0;
        int prevActive = readActiveTextureUnit(aux);
        boolean switched = false;
        int rawW = 0;
        int rawH = 0;
        try {
            if (prevActive != targetUnit) {
                aux.activeTexture(targetUnit);
                switched = true;
            }
            int texId = aux.getGlInteger(GL_TEXTURE_BINDING_2D);
            if (texId > 0) {
                int start = (texId * 0x9E3779B9) & TEX_DIM_CACHE_MASK;
                int slot = start;
                boolean hit = false;
                for (int i = 0; i < TEX_DIM_CACHE_SLOTS; i++) {
                    int idx = (start + i) & TEX_DIM_CACHE_MASK;
                    int cached = this.cachedTexDimId[idx];
                    if (cached == texId) {
                        rawW = this.cachedTexDimW[idx];
                        rawH = this.cachedTexDimH[idx];
                        hit = true;
                        break;
                    }
                    if (cached == 0) {
                        slot = idx;
                        break;
                    }
                }
                if (!hit) {
                    int qw = aux.getTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
                    int qh = aux.getTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);
                    rawW = Math.max(0, qw);
                    rawH = Math.max(0, qh);
                    this.cachedTexDimId[slot] = texId;
                    this.cachedTexDimW[slot] = rawW;
                    this.cachedTexDimH[slot] = rawH;
                }
            }
        } finally {
            if (switched) {
                aux.activeTexture(prevActive);
            }
        }
        int outW = (rawW >= ATLAS_MIN_WIDTH && rawH > 0) ? rawW : 0;
        int outH = (rawW >= ATLAS_MIN_WIDTH && rawH > 0) ? rawH : 0;
        if (this.lastUploadedAtlasProg == program
                && this.lastUploadedAtlasW == outW
                && this.lastUploadedAtlasH == outH) {
            return;
        }
        aux.uniform2i(locAtlas, outW, outH);
        this.lastUploadedAtlasProg = program;
        this.lastUploadedAtlasW = outW;
        this.lastUploadedAtlasH = outH;
    }

    private static void putSkyVoidVertex(FloatBuffer fb, float x, float y, float z) {
        fb.put(x).put(y).put(z).put(0.0f).put(0.0f).put(0.0f).put(1.0f);
    }

    private static ByteBuffer buildSkyVoidVertices() {
        int totalBytes = SKY_VOID_VERTEX_COUNT * SKY_VOID_FLOATS_PER_VERTEX * 4;
        ByteBuffer buf = ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder());
        FloatBuffer fb = buf.asFloatBuffer();
        double step = (Math.PI * 2.0) / SKY_VOID_SEGMENTS;
        for (int i = 0; i < SKY_VOID_SEGMENTS; i++) {
            double a0 = i * step;
            double a1 = (i + 1) * step;
            float x0 = (float) Math.cos(a0) * SKY_VOID_RADIUS;
            float z0 = (float) Math.sin(a0) * SKY_VOID_RADIUS;
            float x1 = (float) Math.cos(a1) * SKY_VOID_RADIUS;
            float z1 = (float) Math.sin(a1) * SKY_VOID_RADIUS;
            // Inward-facing CCW horizon skirt quad (2 triangles).
            putSkyVoidVertex(fb, x0, SKY_VOID_TOP_Y, z0);
            putSkyVoidVertex(fb, x0, SKY_VOID_BOTTOM_Y, z0);
            putSkyVoidVertex(fb, x1, SKY_VOID_BOTTOM_Y, z1);
            putSkyVoidVertex(fb, x0, SKY_VOID_TOP_Y, z0);
            putSkyVoidVertex(fb, x1, SKY_VOID_BOTTOM_Y, z1);
            putSkyVoidVertex(fb, x1, SKY_VOID_TOP_Y, z1);
            // Upward-facing CCW bottom void cap triangle.
            putSkyVoidVertex(fb, 0.0f, SKY_VOID_BOTTOM_Y, 0.0f);
            putSkyVoidVertex(fb, x1, SKY_VOID_BOTTOM_Y, z1);
            putSkyVoidVertex(fb, x0, SKY_VOID_BOTTOM_Y, z0);
        }
        buf.position(0);
        buf.limit(totalBytes);
        return buf;
    }

    private GlCallbacks ensureSkyVoidMesh() {
        if (this.ownedSkyVoidVao > 0 && this.ownedSkyVoidVbo > 0) {
            return this.ownedSkyVoidGl != null ? this.ownedSkyVoidGl : resolveAuxGl();
        }
        if (this.skyVoidMeshFailed) {
            return null;
        }
        GlCallbacks aux = resolveAuxGl();
        if (!aux.hasExtendedGlOps()) {
            this.skyVoidMeshFailed = true;
            return null;
        }
        int prevVao = 0;
        int prevArrayBuf = 0;
        boolean savedBindings = false;
        int vao = 0;
        int vbo = 0;
        try {
            vao = aux.genVertexArray();
            if (vao <= 0) {
                this.skyVoidMeshFailed = true;
                return null;
            }
            vbo = aux.genBuffer();
            if (vbo <= 0) {
                this.skyVoidMeshFailed = true;
                safeDeleteSkyVoidMesh(aux, vao, 0);
                return null;
            }
            prevVao = Math.max(0, aux.getGlInteger(GL_VERTEX_ARRAY_BINDING));
            prevArrayBuf = Math.max(0, aux.getGlInteger(GL_ARRAY_BUFFER_BINDING));
            savedBindings = true;
            aux.bindVertexArray(vao);
            aux.bindBuffer(GL_ARRAY_BUFFER, vbo);
            aux.bufferData(GL_ARRAY_BUFFER, buildSkyVoidVertices(), GL_STATIC_DRAW);
            int stride = SKY_VOID_FLOATS_PER_VERTEX * 4;
            aux.enableVertexAttribArray(0);
            aux.vertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0L);
            aux.enableVertexAttribArray(1);
            aux.vertexAttribPointer(1, 4, GL_FLOAT, false, stride, 12L);
            this.ownedSkyVoidVao = vao;
            this.ownedSkyVoidVbo = vbo;
            this.ownedSkyVoidGl = aux;
            return aux;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            this.skyVoidMeshFailed = true;
            safeDeleteSkyVoidMesh(aux, vao, vbo);
            logWarn(diag, "GBUFFER_SKY_VOID_MESH_FAILED", "Failed creating sky void skirt VAO/VBO: " + t);
            return null;
        } finally {
            if (savedBindings) {
                Throwable first = null;
                try {
                    aux.bindVertexArray(prevVao);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureSkyVoidMesh.bindVao", first, t);
                }
                try {
                    aux.bindBuffer(GL_ARRAY_BUFFER, prevArrayBuf);
                } catch (Throwable t) {
                    first = recordRestoreFailure("ensureSkyVoidMesh.bindBuffer", first, t);
                }
                if (first instanceof VirtualMachineError) {
                    throw (VirtualMachineError) first;
                }
            }
        }
    }

    private void safeDeleteSkyVoidMesh(GlCallbacks aux, int vao, int vbo) {
        if (vao > 0) {
            try {
                aux.deleteVertexArray(vao);
            } catch (Throwable dt) {
                if (dt instanceof VirtualMachineError) {
                    throw (VirtualMachineError) dt;
                }
                logWarn(diag, "GBUFFER_SKY_VOID_VAO_DELETE_FAILED",
                        "deleteVertexArray(" + vao + ") failed: " + dt);
            }
        }
        if (vbo > 0) {
            try {
                aux.deleteBuffer(vbo);
            } catch (Throwable dt) {
                if (dt instanceof VirtualMachineError) {
                    throw (VirtualMachineError) dt;
                }
                logWarn(diag, "GBUFFER_SKY_VOID_VBO_DELETE_FAILED",
                        "deleteBuffer(" + vbo + ") failed: " + dt);
            }
        }
    }

    private void drawSkyVoidSkirtIfNeeded(int program) {
        if (program <= 0 || this.skyVoidDrawnThisFrame) {
            return;
        }
        GlCallbacks aux = ensureSkyVoidMesh();
        if (aux == null || this.ownedSkyVoidVao <= 0) {
            return;
        }
        int baseSlot = resolveUniformCacheSlot(program);
        int locRenderStage = this.cachedLocRenderStage[baseSlot];
        int prevRenderStage = this.cachedLastRenderStage[baseSlot];
        boolean changedRenderStage = false;
        boolean prevDepthMask;
        boolean prevCull;
        int rawMaxDrawBuffers = 0;
        int savedIndexedBlendCount = 0;
        boolean anyIndexedBlendEnabled = false;
        boolean prevBlend;
        int prevVao;
        try {
            if (this.fastHostStateRestore) {
                prevDepthMask = false;
                prevCull = true;
                prevBlend = false;
                prevVao = 0;
            } else {
                prevDepthMask = aux.getDepthWriteMask();
                prevCull = aux.isGlCapEnabled(GL_CULL_FACE);
                if (aux.supportsIndexedGlCaps()) {
                    rawMaxDrawBuffers = queryMaxDrawBuffersCached(aux);
                    if (rawMaxDrawBuffers > 0) {
                        int count = Math.min(rawMaxDrawBuffers, MAX_INDEXED_BLEND_BUFFERS);
                        boolean[] slots = this.savedSkyVoidBlend;
                        if (slots.length < count) {
                            slots = new boolean[count];
                            this.savedSkyVoidBlend = slots;
                        }
                        for (int i = 0; i < count; i++) {
                            boolean en = aux.isGlCapEnabledIndexed(GL_BLEND, i);
                            slots[i] = en;
                            if (en) {
                                anyIndexedBlendEnabled = true;
                            }
                        }
                        savedIndexedBlendCount = count;
                    }
                }
                prevBlend = savedIndexedBlendCount == 0 && aux.isGlCapEnabled(GL_BLEND);
                prevVao = Math.max(0, aux.getGlInteger(GL_VERTEX_ARRAY_BINDING));
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            this.skyVoidMeshFailed = true;
            logWarn(diag, "GBUFFER_SKY_VOID_STATE_FAILED",
                    "Failed capturing sky void skirt GL state: " + t);
            return;
        }
        boolean disabledIndexedBlend = false;
        boolean disabledScalarBlend = false;
        try {
            if (locRenderStage >= 0 && prevRenderStage != MC_RENDER_STAGE_VOID) {
                gl.uniform1i(locRenderStage, MC_RENDER_STAGE_VOID);
                this.cachedLastRenderStage[baseSlot] = MC_RENDER_STAGE_VOID;
                changedRenderStage = true;
            }
            if (this.fastHostStateRestore || prevDepthMask) {
                aux.depthMask(false);
            }
            if (prevCull) {
                aux.setGlCapEnabled(GL_CULL_FACE, false);
            }
            if (savedIndexedBlendCount > 0) {
                if (anyIndexedBlendEnabled) {
                    disabledIndexedBlend = true;
                    if (savedIndexedBlendCount < rawMaxDrawBuffers) {
                        boolean[] slots = this.savedSkyVoidBlend;
                        for (int i = 0; i < savedIndexedBlendCount; i++) {
                            if (slots[i]) {
                                aux.setGlCapEnabledIndexed(GL_BLEND, i, false);
                            }
                        }
                    } else {
                        aux.setGlCapEnabled(GL_BLEND, false);
                    }
                }
            } else if (prevBlend) {
                disabledScalarBlend = true;
                aux.setGlCapEnabled(GL_BLEND, false);
            } else if (this.fastHostStateRestore) {
                aux.setGlCapEnabled(GL_BLEND, false);
            }
            aux.bindVertexArray(this.ownedSkyVoidVao);
            aux.drawArrays(GL_TRIANGLES, 0, SKY_VOID_VERTEX_COUNT);
            this.skyVoidDrawnThisFrame = true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            this.skyVoidMeshFailed = true;
            logWarn(diag, "GBUFFER_SKY_VOID_DRAW_FAILED", "Failed drawing sky void skirt: " + t);
        } finally {
            Throwable first = null;
            try {
                aux.bindVertexArray(prevVao);
            } catch (Throwable t) {
                first = recordRestoreFailure("drawSkyVoidSkirt.bindVao", first, t);
            }
            if (disabledIndexedBlend) {
                boolean[] slots = this.savedSkyVoidBlend;
                for (int i = 0; i < savedIndexedBlendCount; i++) {
                    try {
                        aux.setGlCapEnabledIndexed(GL_BLEND, i, slots[i]);
                    } catch (Throwable t) {
                        first = recordRestoreFailure("drawSkyVoidSkirt.blend[" + i + "]", first, t);
                    }
                }
            } else if (disabledScalarBlend) {
                try {
                    aux.setGlCapEnabled(GL_BLEND, true);
                } catch (Throwable t) {
                    first = recordRestoreFailure("drawSkyVoidSkirt.blend", first, t);
                }
            }
            if (prevCull) {
                try {
                    aux.setGlCapEnabled(GL_CULL_FACE, true);
                } catch (Throwable t) {
                    first = recordRestoreFailure("drawSkyVoidSkirt.cull", first, t);
                }
            }
            if (prevDepthMask) {
                try {
                    aux.depthMask(true);
                } catch (Throwable t) {
                    first = recordRestoreFailure("drawSkyVoidSkirt.depthMask", first, t);
                }
            }
            if (changedRenderStage) {
                int restoreStage = prevRenderStage >= 0 ? prevRenderStage : resolveRenderStage(STAGE_GBUFFERS_SKYBASIC);
                try {
                    gl.uniform1i(locRenderStage, restoreStage);
                    this.cachedLastRenderStage[baseSlot] = restoreStage;
                } catch (Throwable t) {
                    first = recordRestoreFailure("drawSkyVoidSkirt.renderStage", first, t);
                }
            }
            if (first instanceof VirtualMachineError) {
                throw (VirtualMachineError) first;
            }
        }
    }

    private void clearGbufferAttachmentsInBeginFrame(int fbW, int fbH) {
        GlCallbacks ext = resolveExtendedGl();
        if (ext == null || gbufferFbo <= 0) {
            return;
        }
        ensureGbufferAttachmentsProbed(ext);
        int mask = (probedGbufferHasColor ? GL_COLOR_BUFFER_BIT : 0)
                | (probedGbufferHasDepth ? GL_DEPTH_BUFFER_BIT : 0);
        if (mask == 0) {
            gbufferClearedThisFrame = true;
            return;
        }
        final boolean fast = this.fastHostStateRestore;
        final boolean willSetDrawBufs = probedGbufferHasColor
                && probedGbufferDrawBuffers != null
                && probedGbufferDrawBuffers.length > 0;
        savedClearColorMask[0] = true;
        savedClearColorMask[1] = true;
        savedClearColorMask[2] = true;
        savedClearColorMask[3] = true;
        boolean savedDepthMask;
        boolean savedScissor;
        boolean savedRasterDiscard;
        double savedClearDepth;
        if (fast) {
            savedDepthMask = true;
            savedScissor = false;
            savedRasterDiscard = false;
            float[] fc = this.uniforms.fogColor;
            savedClearColor[0] = Float.isFinite(fc[0]) ? fc[0] : 0.0f;
            savedClearColor[1] = Float.isFinite(fc[1]) ? fc[1] : 0.0f;
            savedClearColor[2] = Float.isFinite(fc[2]) ? fc[2] : 0.0f;
            savedClearColor[3] = 0.0f;
            savedClearDepth = 1.0d;
        } else {
            ext.getColorWriteMask(savedClearColorMask);
            savedDepthMask = ext.getDepthWriteMask();
            savedScissor = ext.isGlCapEnabled(GL_SCISSOR_TEST);
            savedRasterDiscard = ext.isGlCapEnabled(GL_RASTERIZER_DISCARD);
            Arrays.fill(savedClearColor, 0.0f);
            ext.getClearColor(savedClearColor);
            savedClearDepth = ext.getClearDepth();
        }
        int savedDrawCount = 0;
        if (willSetDrawBufs && defaultDrawBuffers == null) {
            if (fast) {
                savedDrawCount = -1;
            } else {
            int maxDraw = queryMaxDrawBuffersCached(ext);
            if (maxDraw <= 0) {
                maxDraw = MAX_GBUFFER_COLOR_ATTACHMENTS;
            } else if (maxDraw > MAX_DRAW_BUFFERS) {
                maxDraw = MAX_DRAW_BUFFERS;
            }
            for (int i = 0; i < maxDraw; i++) {
                int buf = ext.getGlInteger(GL_DRAW_BUFFER0 + i);
                savedClearDrawBufs[i] = buf;
                if (buf != GL_NONE) {
                    savedDrawCount = i + 1;
                }
            }
            }
        }
        boolean changedViewport = false;
        if (hasSavedFrameViewport && fbW > 0 && fbH > 0
                && (savedFrameViewport[0] != 0 || savedFrameViewport[1] != 0
                        || savedFrameViewport[2] != fbW || savedFrameViewport[3] != fbH)) {
            viewportInternal(0, 0, fbW, fbH);
            changedViewport = true;
        }
        boolean changedDrawBufs = false;
        try {
            if (willSetDrawBufs) {
                drawBuffersInternal(probedGbufferDrawBuffers);
                changedDrawBufs = true;
            }
            ext.colorMask(true, true, true, true);
            ext.depthMask(true);
            if (fast || savedScissor) {
                ext.setGlCapEnabled(GL_SCISSOR_TEST, false);
            }
            if (fast || savedRasterDiscard) {
                ext.setGlCapEnabled(GL_RASTERIZER_DISCARD, false);
            }
            if (probedGbufferHasColor) {
                ext.clearColor(0.0f, 0.0f, 0.0f, 0.0f);
            }
            if (probedGbufferHasDepth) {
                ext.clearDepth(1.0d);
            }
            ext.clear(mask);
            gbufferClearedThisFrame = true;
        } finally {
            if (probedGbufferHasColor) {
                ext.clearColor(savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
            }
            if (probedGbufferHasDepth) {
                ext.clearDepth(savedClearDepth);
            }
            ext.colorMask(savedClearColorMask[0], savedClearColorMask[1], savedClearColorMask[2], savedClearColorMask[3]);
            ext.depthMask(savedDepthMask);
            if (savedScissor) {
                ext.setGlCapEnabled(GL_SCISSOR_TEST, true);
            }
            if (savedRasterDiscard) {
                ext.setGlCapEnabled(GL_RASTERIZER_DISCARD, true);
            }
            if (changedDrawBufs && defaultDrawBuffers == null && savedDrawCount >= 0) {
                if (savedDrawCount > 0) {
                    drawBuffersInternal(Arrays.copyOf(savedClearDrawBufs, savedDrawCount));
                } else {
                    drawBuffersInternal(null);
                }
            }
            if (changedViewport) {
                viewportInternal(savedFrameViewport[0], savedFrameViewport[1], savedFrameViewport[2], savedFrameViewport[3]);
            }
        }
    }

    private int queryMaxDrawBuffersCached(GlCallbacks cb) {
        if (cb == null) {
            return 0;
        }
        if (this.cachedMaxDrawBuffersGl == cb && this.cachedMaxDrawBuffers >= 0) {
            return this.cachedMaxDrawBuffers;
        }
        int val = cb.getGlInteger(GL_MAX_DRAW_BUFFERS);
        this.cachedMaxDrawBuffersGl = cb;
        this.cachedMaxDrawBuffers = Math.max(0, val);
        return val;
    }

    private void ensureGbufferAttachmentsProbed(GlCallbacks ext) {
        if (probedGbufferFboId == gbufferFbo) {
            return;
        }
        int maxDraw = queryMaxDrawBuffersCached(ext);
        int limit = (maxDraw > 0) ? Math.min(MAX_GBUFFER_COLOR_ATTACHMENTS, maxDraw) : MAX_GBUFFER_COLOR_ATTACHMENTS;
        int probe0 = ext.getFramebufferAttachmentObjectType(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0);
        if (probe0 < 0) {
            probedGbufferDrawBuffers = defaultDrawBuffers != null
                    ? copyDrawBuffers(defaultDrawBuffers)
                    : new int[] { GL_COLOR_ATTACHMENT0 };
            probedGbufferHasColor = true;
            probedGbufferHasDepth = true;
            probedGbufferFboId = gbufferFbo;
            return;
        }
        int[] found = new int[limit];
        int highest = 0;
        for (int i = 0; i < limit; i++) {
            int type = (i == 0)
                    ? probe0
                    : ext.getFramebufferAttachmentObjectType(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i);
            if (type > GL_NONE) {
                found[i] = GL_COLOR_ATTACHMENT0 + i;
                highest = i + 1;
            } else {
                found[i] = GL_NONE;
            }
        }
        probedGbufferDrawBuffers = highest > 0 ? Arrays.copyOf(found, highest) : null;
        probedGbufferHasColor = highest > 0;
        int depthType = ext.getFramebufferAttachmentObjectType(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT);
        probedGbufferHasDepth = depthType != GL_NONE;
        probedGbufferFboId = gbufferFbo;
    }

    private void uploadTextureMatricesIfActive() {
        if (enabled && currentProgram > 0 && isGbufferStage(currentStage) && canUploadToActiveProgram()) {
            bypassDepth++;
            try {
                int slot = resolveUniformCacheSlot(currentProgram);
                int loc = cachedLocTexMatrix[slot];
                if (loc >= 0) {
                    gl.uniformMatrix4fv(loc, TEXTURE_MATRIX_COUNT, false, this.textureMatrices);
                }
            } finally {
                bypassDepth--;
            }
        }
    }

    private void uploadGbufferUniforms(int program, int stage, int resolvedStage) {
        int slot = resolveUniformCacheSlot(program);
        int locTex = cachedLocTexMatrix[slot];
        if (locTex >= 0 && isGbufferStage(stage)) {
            gl.uniformMatrix4fv(locTex, TEXTURE_MATRIX_COUNT, false, this.textureMatrices);
        }
        int locChunk = cachedLocChunkOffset[slot];
        if (locChunk >= 0) {
            gl.uniform3f(locChunk, this.chunkOffset[0], this.chunkOffset[1], this.chunkOffset[2]);
        }
        int locAlpha = cachedLocAlphaTestRef[slot];
        if (locAlpha >= 0) {
            gl.uniform1f(locAlpha, resolveAlphaTestRef(stage, resolvedStage));
        }
        int locEntityColor = cachedLocEntityColor[slot];
        if (locEntityColor >= 0) {
            gl.uniform4f(
                    locEntityColor,
                    sanitizeFinite(this.uniforms.entityColor[0]),
                    sanitizeFinite(this.uniforms.entityColor[1]),
                    sanitizeFinite(this.uniforms.entityColor[2]),
                    sanitizeFinite(this.uniforms.entityColor[3]));
        }
        int locEntityId = cachedLocEntityId[slot];
        if (locEntityId >= 0) {
            gl.uniform1i(locEntityId, this.entityId);
        }
        uploadRenderStageForSlotIfDirty(slot, stage);
        bindDefaultPbrSamplersIfPresent(slot, stage);
        uploadAtlasSizeIfPresent(program, slot, stage, false);
    }

    private float resolveAlphaTestRef(int stage, int resolvedStage) {
        if (isValidStage(stage)) {
            float s = this.stageAlphaTestRef[stage];
            if (Float.isFinite(s)) {
                return s;
            }
        }
        if (isValidStage(resolvedStage)) {
            float r = this.stageAlphaTestRef[resolvedStage];
            if (Float.isFinite(r)) {
                return r;
            }
        }
        return sanitizeFinite(this.uniforms.alphaTestRef);
    }

    private int resolveUniformCacheSlot(int program) {
        int start = (program * 0x9E3779B9) & UNIFORM_CACHE_MASK;
        for (int i = 0; i < UNIFORM_CACHE_SLOTS; i++) {
            int slot = (start + i) & UNIFORM_CACHE_MASK;
            int cached = this.cachedProgId[slot];
            if (cached == program) {
                return slot;
            }
            if (cached == 0) {
                populateUniformCacheSlot(slot, program);
                return slot;
            }
        }
        populateUniformCacheSlot(start, program);
        return start;
    }

    private void populateUniformCacheSlot(int slot, int program) {
        this.cachedProgId[slot] = 0;
        int locTex = gl.getUniformLocation(program, "marrow_TextureMatrix");
        if (locTex < 0) {
            locTex = gl.getUniformLocation(program, "marrow_TextureMatrix[0]");
        }
        this.cachedLocTexMatrix[slot] = locTex;
        this.cachedLocChunkOffset[slot] = gl.getUniformLocation(program, "chunkOffset");
        this.cachedLocAlphaTestRef[slot] = gl.getUniformLocation(program, "alphaTestRef");
        this.cachedLocEntityColor[slot] = gl.getUniformLocation(program, "entityColor");
        this.cachedLocEntityId[slot] = gl.getUniformLocation(program, "entityId");
        this.cachedLocRenderStage[slot] = gl.getUniformLocation(program, "renderStage");
        this.cachedLastRenderStage[slot] = -1;
        this.cachedLocNormals[slot] = gl.getUniformLocation(program, "normals");
        this.cachedLocSpecular[slot] = gl.getUniformLocation(program, "specular");
        this.cachedLocAtlasSize[slot] = gl.getUniformLocation(program, "atlasSize");
        this.cachedProgId[slot] = program;
    }

    /**
     * Multiplies column-major 4x4 matrices {@code dst = a * b}. Safe when
     * {@code dst} aliases {@code a} or {@code b}.
     */
    public static void multiply4x4(float[] a, float[] b, float[] dst) {
        validateMatrix(a, "a");
        validateMatrix(b, "b");
        validateMatrix(dst, "dst");
        float a00 = a[0]; float a01 = a[4]; float a02 = a[8]; float a03 = a[12];
        float a10 = a[1]; float a11 = a[5]; float a12 = a[9]; float a13 = a[13];
        float a20 = a[2]; float a21 = a[6]; float a22 = a[10]; float a23 = a[14];
        float a30 = a[3]; float a31 = a[7]; float a32 = a[11]; float a33 = a[15];
        for (int col = 0; col < 4; col++) {
            int o = col * 4;
            float b0 = b[o];
            float b1 = b[o + 1];
            float b2 = b[o + 2];
            float b3 = b[o + 3];
            dst[o] = a00 * b0 + a01 * b1 + a02 * b2 + a03 * b3;
            dst[o + 1] = a10 * b0 + a11 * b1 + a12 * b2 + a13 * b3;
            dst[o + 2] = a20 * b0 + a21 * b1 + a22 * b2 + a23 * b3;
            dst[o + 3] = a30 * b0 + a31 * b1 + a32 * b2 + a33 * b3;
        }
    }

    /**
     * Computes the Gauss-Jordan inverse of column-major 4x4 matrix {@code src}
     * using partial pivoting in {@code double} precision, matching
     * {@code math.m4_invert} in {@code packages/core/math/mat.blood}.
     *
     * <p>Safe when {@code src == dst}. On singular, severely ill-conditioned,
     * overflowing, or non-finite input, writes the identity matrix to {@code dst}
     * and returns {@code false}.
     */
    public static boolean invert4x4(float[] src, float[] dst) {
        return invert4x4(src, dst, STATIC_INVERT_SCRATCH.get());
    }

    /**
     * Zero-allocation variant of {@link #invert4x4(float[], float[])} using a
     * caller-supplied scratch array of length at least 32.
     */
    public static boolean invert4x4(float[] src, float[] dst, double[] scratch32) {
        validateMatrix(src, "src");
        validateMatrix(dst, "dst");
        if (scratch32 == null || scratch32.length < 32) {
            throw new IllegalArgumentException("scratch32 must have length >= 32");
        }
        double scale = 0.0;
        for (int i = 0; i < 16; i++) {
            double v = Math.abs(src[i]);
            if (!Double.isFinite(v)) {
                setIdentity4x4(dst);
                return false;
            }
            if (v > scale) {
                scale = v;
            }
        }
        if (!(scale > 0.0)) {
            setIdentity4x4(dst);
            return false;
        }
        double eps = scale * 1.0e-12;
        for (int r = 0; r < 4; r++) {
            int row = r * 8;
            for (int c = 0; c < 4; c++) {
                scratch32[row + c] = src[c * 4 + r];
                scratch32[row + 4 + c] = (r == c) ? 1.0 : 0.0;
            }
        }
        for (int col = 0; col < 4; col++) {
            int piv = col;
            double best = Math.abs(scratch32[col * 8 + col]);
            for (int r = col + 1; r < 4; r++) {
                double v = Math.abs(scratch32[r * 8 + col]);
                if (v > best) {
                    best = v;
                    piv = r;
                }
            }
            if (!(best > eps)) {
                setIdentity4x4(dst);
                return false;
            }
            if (piv != col) {
                int rA = col * 8;
                int rB = piv * 8;
                for (int c = 0; c < 8; c++) {
                    double tmp = scratch32[rA + c];
                    scratch32[rA + c] = scratch32[rB + c];
                    scratch32[rB + c] = tmp;
                }
            }
            int pivRow = col * 8;
            double invDiag = 1.0 / scratch32[pivRow + col];
            for (int c = 0; c < 8; c++) {
                scratch32[pivRow + c] *= invDiag;
            }
            for (int r = 0; r < 4; r++) {
                if (r != col) {
                    int row = r * 8;
                    double factor = scratch32[row + col];
                    if (factor != 0.0) {
                        for (int c = 0; c < 8; c++) {
                            scratch32[row + c] -= factor * scratch32[pivRow + c];
                        }
                    }
                }
            }
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                double sum = 0.0;
                for (int k = 0; k < 4; k++) {
                    sum += (double) src[k * 4 + r] * scratch32[k * 8 + 4 + c];
                }
                double want = (r == c) ? 1.0 : 0.0;
                if (!(Math.abs(sum - want) <= 1.0e-2)) {
                    setIdentity4x4(dst);
                    return false;
                }
            }
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                double v = scratch32[r * 8 + 4 + c];
                if (!Double.isFinite(v) || Math.abs(v) > Float.MAX_VALUE) {
                    setIdentity4x4(dst);
                    return false;
                }
            }
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                dst[c * 4 + r] = (float) scratch32[r * 8 + 4 + c];
            }
        }
        return true;
    }

    // -----------------------------------------------------------------------
    // ShaderFrameUniforms (zero-allocation per-frame uniform snapshot)
    // -----------------------------------------------------------------------

    /**
     * Reusable per-frame shaderpack uniform snapshot performing zero heap
     * allocations on steady-state updates and serialization.
     *
     * <p>Binary layout of {@link #serializeToLittleEndian(byte[], int)}
     * ({@value #SERIALIZED_BYTES} bytes, 16-byte aligned):
     * <ol>
     *   <li>{@code 0..16}: compact header ({@code u32 magic = "MSFU"},
     *       {@code u16 version = 1}, {@code u16 fieldCount = 53},
     *       {@code u32 totalBytes = 992}, {@code u32 flags}).</li>
     *   <li>{@code 16..912}: exact 896-byte {@code std140} {@code StdUniformFrame}
     *       block matching {@code pack_std_uniform_frame_std140} in
     *       {@code packages/engine/gpu/pass_graph_rt.blood} and the canonical
     *       uniform IDs in {@code packages/core/glsl/uniforms.blood}.</li>
     *   <li>{@code 912..992}: 80-byte extended block holding full-precision
     *       {@code f64[3]} {@code cameraPosition} and
     *       {@code previousCameraPosition}, {@code screenBrightness} (id 40),
     *       {@code heldItemId} (id 42), {@code heldBlockLightValue} (id 43),
     *       {@code heldItemId2} (id 44), {@code heldBlockLightValue2} (id 45),
     *       {@code moonPhase} (id 8), {@code dimensionId}, and 4-byte zero pad.</li>
     * </ol>
     */
    public static final class ShaderFrameUniforms {

        /** Magic word {@code "MSFU"} written at offset 0 (little-endian). */
        public static final int UNIFORMS_MAGIC = 0x4D534655;
        /** Wire format version written at offset 4. */
        public static final int UNIFORMS_VERSION = 1;
        /** Number of serialized uniform fields (44 {@code std140} + 9 extended). */
        public static final int UNIFORMS_FIELD_COUNT = 53;
        /** Header flag bit 0 indicating previous-frame matrices are initialized. */
        public static final int FLAG_HAS_PREVIOUS = 1;

        /** Compact header byte size. */
        public static final int HEADER_BYTES = 16;
        /** Embedded {@code std140} {@code StdUniformFrame} byte size. */
        public static final int STD_UBO_BYTES = 896;
        /** Extended block byte size (double camera coords and remaining scalars). */
        public static final int EXT_BYTES = 80;
        /** Total serialized byte size ({@code 16 + 896 + 80 = 992}, 16-byte aligned). */
        public static final int SERIALIZED_BYTES = HEADER_BYTES + STD_UBO_BYTES + EXT_BYTES;

        /** Header {@code u32 magic} offset. */
        public static final int OFF_MAGIC = 0;
        /** Header {@code u16 version} offset. */
        public static final int OFF_VERSION = 4;
        /** Header {@code u16 fieldCount} offset. */
        public static final int OFF_FIELD_COUNT = 6;
        /** Header {@code u32 totalBytes} offset. */
        public static final int OFF_TOTAL_BYTES = 8;
        /** Header {@code u32 flags} offset. */
        public static final int OFF_FLAGS = 12;

        /** Base offset of the embedded 896-byte {@code StdUniformFrame} block. */
        public static final int OFF_STD_UBO = HEADER_BYTES;

        // Exact StdUniformFrame std140 offsets relative to OFF_STD_UBO (matching pass_graph_rt.blood).
        public static final int STD_OFF_GBUFFER_MODEL_VIEW = 0;
        public static final int STD_OFF_GBUFFER_MODEL_VIEW_INV = 64;
        public static final int STD_OFF_GBUFFER_PROJECTION = 128;
        public static final int STD_OFF_GBUFFER_PROJECTION_INV = 192;
        public static final int STD_OFF_GBUFFER_PREV_MODEL_VIEW = 256;
        public static final int STD_OFF_GBUFFER_PREV_PROJECTION = 320;
        public static final int STD_OFF_SHADOW_MODEL_VIEW = 384;
        public static final int STD_OFF_SHADOW_PROJECTION = 448;
        public static final int STD_OFF_SHADOW_MODEL_VIEW_INV = 512;
        public static final int STD_OFF_SHADOW_PROJECTION_INV = 576;
        public static final int STD_OFF_SUN_POSITION = 640;
        public static final int STD_OFF_MOON_POSITION = 656;
        public static final int STD_OFF_SHADOW_LIGHT_POSITION = 672;
        public static final int STD_OFF_UP_POSITION = 688;
        public static final int STD_OFF_CAMERA_POSITION = 704;
        public static final int STD_OFF_PREV_CAMERA_POSITION = 720;
        public static final int STD_OFF_ENTITY_COLOR = 736;
        public static final int STD_OFF_FOG_COLOR = 752;
        public static final int STD_OFF_SKY_COLOR = 768;
        public static final int STD_OFF_VIEW_WIDTH = 784;
        public static final int STD_OFF_VIEW_HEIGHT = 788;
        public static final int STD_OFF_ASPECT_RATIO = 792;
        public static final int STD_OFF_ALPHA_TEST_REF = 796;
        public static final int STD_OFF_FRAME_TIME = 800;
        public static final int STD_OFF_FRAME_TIME_COUNTER = 804;
        public static final int STD_OFF_FRAME_COUNTER = 808;
        public static final int STD_OFF_WORLD_TIME = 812;
        public static final int STD_OFF_WORLD_DAY = 816;
        public static final int STD_OFF_IS_EYE_IN_WATER = 820;
        public static final int STD_OFF_EYE_ALTITUDE = 824;
        public static final int STD_OFF_RAIN_STRENGTH = 828;
        public static final int STD_OFF_WETNESS = 832;
        public static final int STD_OFF_NEAR = 836;
        public static final int STD_OFF_FAR = 840;
        public static final int STD_OFF_CENTER_DEPTH_SMOOTH = 844;
        public static final int STD_OFF_NIGHT_VISION = 848;
        public static final int STD_OFF_BLINDNESS = 852;
        public static final int STD_OFF_DARKNESS_FACTOR = 856;
        public static final int STD_OFF_SUN_ANGLE = 860;
        public static final int STD_OFF_SHADOW_ANGLE = 864;
        public static final int STD_OFF_FOG_START = 868;
        public static final int STD_OFF_FOG_END = 872;
        public static final int STD_OFF_PAD0 = 876;
        public static final int STD_OFF_EYE_BRIGHTNESS = 880;
        public static final int STD_OFF_EYE_BRIGHTNESS_SMOOTH = 888;

        // Extended block offsets (absolute from payload start).
        public static final int OFF_EXT_BASE = HEADER_BYTES + STD_UBO_BYTES;
        public static final int OFF_EXT_CAMERA_POS_F64 = OFF_EXT_BASE;
        public static final int OFF_EXT_PREV_CAMERA_POS_F64 = OFF_EXT_BASE + 24;
        public static final int OFF_EXT_SCREEN_BRIGHTNESS = OFF_EXT_BASE + 48;
        public static final int OFF_EXT_HELD_ITEM_ID = OFF_EXT_BASE + 52;
        public static final int OFF_EXT_HELD_BLOCK_LIGHT = OFF_EXT_BASE + 56;
        public static final int OFF_EXT_HELD_ITEM_ID_2 = OFF_EXT_BASE + 60;
        public static final int OFF_EXT_HELD_BLOCK_LIGHT_2 = OFF_EXT_BASE + 64;
        public static final int OFF_EXT_MOON_PHASE = OFF_EXT_BASE + 68;
        public static final int OFF_EXT_DIMENSION_ID = OFF_EXT_BASE + 72;
        public static final int OFF_EXT_PAD0 = OFF_EXT_BASE + 76;

        // Column-major 4x4 matrices.
        public final float[] gbufferModelView = new float[16];
        public final float[] gbufferModelViewInverse = new float[16];
        public final float[] gbufferPreviousModelView = new float[16];
        public final float[] gbufferProjection = new float[16];
        public final float[] gbufferProjectionInverse = new float[16];
        public final float[] gbufferPreviousProjection = new float[16];
        public final float[] shadowModelView = new float[16];
        public final float[] shadowModelViewInverse = new float[16];
        public final float[] shadowProjection = new float[16];
        public final float[] shadowProjectionInverse = new float[16];

        // Double-precision camera positions.
        public final double[] cameraPosition = new double[3];
        public final double[] previousCameraPosition = new double[3];

        // Celestial and color vectors.
        public final float[] sunPosition = new float[] { 0.0f, 100.0f, 0.0f };
        public final float[] moonPosition = new float[] { 0.0f, -100.0f, 0.0f };
        public final float[] shadowLightPosition = new float[] { 0.0f, 100.0f, 0.0f };
        public final float[] upPosition = new float[] { 0.0f, 100.0f, 0.0f };
        public final float[] fogColor = new float[3];
        public final float[] skyColor = new float[3];
        public final float[] entityColor = new float[4];

        // Time, weather, and celestial scalars.
        public float sunAngle = 0.25f;
        public float shadowAngle = 0.25f;
        public int worldTime = 6000;
        public int worldDay;
        public float frameTimeCounter;
        public float frameTime = 1.0f / 60.0f;
        public int frameCounter;
        public float rainStrength;
        public float wetness;

        // Lighting and status effects.
        public final int[] eyeBrightness = new int[] { 0, MAX_EYE_LIGHT };
        public final int[] eyeBrightnessSmooth = new int[] { 0, MAX_EYE_LIGHT };
        public float nightVision;
        public float blindness;
        public float darknessFactor;
        public int isEyeInWater;
        public float centerDepthSmooth = 1.0f;

        // Camera, viewport, fog, and pass scalars.
        public float near = 0.05f;
        public float far = 256.0f;
        public float viewWidth = DEFAULT_VIEW_WIDTH;
        public float viewHeight = DEFAULT_VIEW_HEIGHT;
        public float aspectRatio = (float) DEFAULT_VIEW_WIDTH / (float) DEFAULT_VIEW_HEIGHT;
        public float screenBrightness;
        public float alphaTestRef = 0.1f;
        public float fogStart = 192.0f;
        public float fogEnd = 256.0f;

        // Held items, moon phase, and dimension.
        public int heldItemId;
        public int heldBlockLightValue;
        public int heldItemId2;
        public int heldBlockLightValue2;
        public int moonPhase;
        public int dimensionId;

        // Exponential smoothing half-lives in seconds (matching glsl/preproc.blood).
        public float wetnessHalfLife = DEFAULT_WETNESS_HALF_LIFE;
        public float drynessHalfLife = DEFAULT_DRYNESS_HALF_LIFE;
        public float eyeBrightnessHalfLife = DEFAULT_EYE_BRIGHTNESS_HALF_LIFE;

        private final double[] invertScratch = new double[32];
        private double eyeBrightnessSmoothBlock;
        private double eyeBrightnessSmoothSky = MAX_EYE_LIGHT;
        private boolean hasCommittedFrame;
        private boolean modelViewPopulated;
        private boolean projectionPopulated;

        /** Creates a uniform snapshot initialized to identity matrices and safe defaults. */
        public ShaderFrameUniforms() {
            reset();
        }

        /** Resets all matrices to identity and scalars to canonical OptiFine/Iris defaults. */
        public void reset() {
            setIdentity4x4(gbufferModelView);
            setIdentity4x4(gbufferModelViewInverse);
            setIdentity4x4(gbufferPreviousModelView);
            setIdentity4x4(gbufferProjection);
            setIdentity4x4(gbufferProjectionInverse);
            setIdentity4x4(gbufferPreviousProjection);
            setIdentity4x4(shadowModelView);
            setIdentity4x4(shadowModelViewInverse);
            setIdentity4x4(shadowProjection);
            setIdentity4x4(shadowProjectionInverse);
            Arrays.fill(cameraPosition, 0.0);
            Arrays.fill(previousCameraPosition, 0.0);
            sunPosition[0] = 0.0f; sunPosition[1] = 100.0f; sunPosition[2] = 0.0f;
            moonPosition[0] = 0.0f; moonPosition[1] = -100.0f; moonPosition[2] = 0.0f;
            shadowLightPosition[0] = 0.0f; shadowLightPosition[1] = 100.0f; shadowLightPosition[2] = 0.0f;
            upPosition[0] = 0.0f; upPosition[1] = 100.0f; upPosition[2] = 0.0f;
            Arrays.fill(fogColor, 0.0f);
            Arrays.fill(skyColor, 0.0f);
            Arrays.fill(entityColor, 0.0f);
            sunAngle = 0.25f;
            shadowAngle = 0.25f;
            worldTime = 6000;
            worldDay = 0;
            frameTimeCounter = 0.0f;
            frameTime = 1.0f / 60.0f;
            frameCounter = 0;
            rainStrength = 0.0f;
            wetness = 0.0f;
            eyeBrightness[0] = 0;
            eyeBrightness[1] = MAX_EYE_LIGHT;
            eyeBrightnessSmooth[0] = 0;
            eyeBrightnessSmooth[1] = MAX_EYE_LIGHT;
            eyeBrightnessSmoothBlock = 0.0;
            eyeBrightnessSmoothSky = MAX_EYE_LIGHT;
            nightVision = 0.0f;
            blindness = 0.0f;
            darknessFactor = 0.0f;
            isEyeInWater = 0;
            centerDepthSmooth = 1.0f;
            near = 0.05f;
            far = 256.0f;
            viewWidth = DEFAULT_VIEW_WIDTH;
            viewHeight = DEFAULT_VIEW_HEIGHT;
            aspectRatio = (float) DEFAULT_VIEW_WIDTH / (float) DEFAULT_VIEW_HEIGHT;
            screenBrightness = 0.0f;
            alphaTestRef = 0.1f;
            fogStart = 192.0f;
            fogEnd = 256.0f;
            heldItemId = 0;
            heldBlockLightValue = 0;
            heldItemId2 = 0;
            heldBlockLightValue2 = 0;
            moonPhase = 0;
            dimensionId = 0;
            wetnessHalfLife = DEFAULT_WETNESS_HALF_LIFE;
            drynessHalfLife = DEFAULT_DRYNESS_HALF_LIFE;
            eyeBrightnessHalfLife = DEFAULT_EYE_BRIGHTNESS_HALF_LIFE;
            hasCommittedFrame = false;
            modelViewPopulated = false;
            projectionPopulated = false;
        }

        /** Returns {@code true} when both model-view and a non-identity projection matrix have been supplied. */
        public boolean hasPopulatedMatrices() {
            return modelViewPopulated && projectionPopulated && !isIdentity4x4(gbufferProjection);
        }

        /** Alias for {@link #hasPopulatedMatrices()} indicating this snapshot is safe to push over {@code HostFrame}. */
        public boolean isPopulated() {
            return hasPopulatedMatrices();
        }

        /** Returns {@code true} when {@link #gbufferModelView} is currently the 4x4 identity matrix. */
        public boolean isModelViewIdentity() {
            return isIdentity4x4(gbufferModelView);
        }

        /** Returns {@code true} when {@link #gbufferProjection} is currently the 4x4 identity matrix. */
        public boolean isProjectionIdentity() {
            return isIdentity4x4(gbufferProjection);
        }

        /**
         * Updates {@link #far} from {@code renderDistanceBlocks} when finite and strictly greater
         * than {@link #near} (aligning MSFU {@code far} with {@link HostAbi#HF_RENDER_DISTANCE}).
         */
        public boolean setRenderDistanceBlocks(float renderDistanceBlocks) {
            if (!Float.isFinite(renderDistanceBlocks) || renderDistanceBlocks <= this.near) {
                return false;
            }
            this.far = renderDistanceBlocks;
            return true;
        }

        /** Updates {@link #viewWidth}, {@link #viewHeight}, and {@link #aspectRatio}. */
        public void setViewport(float width, float height) {
            float w = (Float.isFinite(width) && width > 0.0f) ? width : DEFAULT_VIEW_WIDTH;
            float h = (Float.isFinite(height) && height > 0.0f) ? height : DEFAULT_VIEW_HEIGHT;
            this.viewWidth = w;
            this.viewHeight = h;
            this.aspectRatio = w / h;
        }

        /** Sets {@link #cameraPosition}, also seeding {@link #previousCameraPosition} before frame 0 ends. */
        public void setCameraPosition(double x, double y, double z) {
            double cx = Double.isFinite(x) ? x : 0.0;
            double cy = Double.isFinite(y) ? y : 0.0;
            double cz = Double.isFinite(z) ? z : 0.0;
            cameraPosition[0] = cx;
            cameraPosition[1] = cy;
            cameraPosition[2] = cz;
            if (!hasCommittedFrame) {
                previousCameraPosition[0] = cx;
                previousCameraPosition[1] = cy;
                previousCameraPosition[2] = cz;
            }
        }

        /**
         * Copies {@code mv[0..15]} into {@link #gbufferModelView}, updates
         * {@link #gbufferModelViewInverse} without allocating, and seeds
         * {@link #gbufferPreviousModelView} before frame 0 ends.
         */
        public boolean setGbufferModelView(float[] mv) {
            validateMatrix(mv, "mv");
            System.arraycopy(mv, 0, gbufferModelView, 0, 16);
            this.modelViewPopulated = true;
            boolean ok = invert4x4(gbufferModelView, gbufferModelViewInverse, invertScratch);
            if (!hasCommittedFrame) {
                System.arraycopy(gbufferModelView, 0, gbufferPreviousModelView, 0, 16);
            }
            return ok;
        }

        /**
         * Copies {@code proj[0..15]} into {@link #gbufferProjection}, updates
         * {@link #gbufferProjectionInverse} without allocating, and seeds
         * {@link #gbufferPreviousProjection} before frame 0 ends.
         */
        public boolean setGbufferProjection(float[] proj) {
            validateMatrix(proj, "proj");
            System.arraycopy(proj, 0, gbufferProjection, 0, 16);
            this.projectionPopulated = true;
            boolean ok = invert4x4(gbufferProjection, gbufferProjectionInverse, invertScratch);
            if (!hasCommittedFrame) {
                System.arraycopy(gbufferProjection, 0, gbufferPreviousProjection, 0, 16);
            }
            return ok;
        }

        /** Recomputes {@link #gbufferModelViewInverse} and {@link #gbufferProjectionInverse} in place. */
        public void updateGbufferInverses() {
            invert4x4(gbufferModelView, gbufferModelViewInverse, invertScratch);
            invert4x4(gbufferProjection, gbufferProjectionInverse, invertScratch);
        }

        /**
         * Exponentially smooths {@link #wetness} toward {@link #rainStrength}
         * over {@code dtSec} seconds using {@link #wetnessHalfLife} when rising
         * and {@link #drynessHalfLife} when falling.
         */
        public void updateWetness(float dtSec) {
            float target = clamp01(rainStrength);
            float current = clamp01(wetness);
            if (!Float.isFinite(dtSec) || dtSec <= 0.0f) {
                wetness = current;
                return;
            }
            if (target == current) {
                wetness = current;
                return;
            }
            float halfLife = target > current ? wetnessHalfLife : drynessHalfLife;
            if (!Float.isFinite(halfLife) || halfLife <= 0.0f) {
                wetness = target;
                return;
            }
            double alpha = -Math.expm1(-((double) dtSec) * LN2 / (double) halfLife);
            double next = current + (target - current) * alpha;
            wetness = clamp01((float) next);
        }

        /**
         * Exponentially smooths {@link #eyeBrightnessSmooth} toward
         * {@link #eyeBrightness} over {@code dtSec} seconds using
         * {@link #eyeBrightnessHalfLife}.
         */
        public void updateEyeBrightnessSmooth(float dtSec) {
            int targetBlock = clampInt(eyeBrightness[0], 0, MAX_EYE_LIGHT);
            int targetSky = clampInt(eyeBrightness[1], 0, MAX_EYE_LIGHT);
            if (!Float.isFinite(dtSec) || dtSec <= 0.0f) {
                return;
            }
            if (!Float.isFinite(eyeBrightnessHalfLife) || eyeBrightnessHalfLife <= 0.0f) {
                eyeBrightnessSmoothBlock = targetBlock;
                eyeBrightnessSmoothSky = targetSky;
            } else {
                double alpha = -Math.expm1(-((double) dtSec) * LN2 / (double) eyeBrightnessHalfLife);
                eyeBrightnessSmoothBlock += (targetBlock - eyeBrightnessSmoothBlock) * alpha;
                eyeBrightnessSmoothSky += (targetSky - eyeBrightnessSmoothSky) * alpha;
            }
            eyeBrightnessSmooth[0] = clampInt((int) Math.round(eyeBrightnessSmoothBlock), 0, MAX_EYE_LIGHT);
            eyeBrightnessSmooth[1] = clampInt((int) Math.round(eyeBrightnessSmoothSky), 0, MAX_EYE_LIGHT);
        }

        /**
         * Updates per-frame timers ({@link #frameTime}, {@link #frameTimeCounter}),
         * {@link #wetness}, and {@link #eyeBrightnessSmooth} for a frame delta of
         * {@code dtSec} seconds.
         */
        public void advanceFrame(float dtSec) {
            float dt = (Float.isFinite(dtSec) && dtSec >= 0.0f) ? dtSec : 0.0f;
            this.frameTime = dt;
            double nextCounter = (Double.isFinite(this.frameTimeCounter) ? this.frameTimeCounter : 0.0) + dt;
            float wrapped = (float) (nextCounter % FRAME_TIME_COUNTER_WRAP);
            this.frameTimeCounter = (wrapped >= FRAME_TIME_COUNTER_WRAP || wrapped < 0.0f) ? 0.0f : wrapped;
            updateWetness(dt);
            updateEyeBrightnessSmooth(dt);
        }

        /**
         * Copies current G-buffer matrices and {@link #cameraPosition} into the
         * previous-frame double-buffer slots and increments {@link #frameCounter}.
         */
        public void rotatePrevious() {
            System.arraycopy(gbufferModelView, 0, gbufferPreviousModelView, 0, 16);
            System.arraycopy(gbufferProjection, 0, gbufferPreviousProjection, 0, 16);
            previousCameraPosition[0] = cameraPosition[0];
            previousCameraPosition[1] = cameraPosition[1];
            previousCameraPosition[2] = cameraPosition[2];
            hasCommittedFrame = true;
            frameCounter++;
        }

        /** Returns {@code true} after at least one frame has been committed via {@link #rotatePrevious()}. */
        public boolean hasCommittedFrame() {
            return hasCommittedFrame;
        }

        /**
         * Computes deterministic view-space {@link #sunPosition},
         * {@link #moonPosition}, {@link #shadowLightPosition}, and
         * {@link #upPosition} (scaled by 100.0), plus normalized {@link #sunAngle}
         * and {@link #shadowAngle}, matching {@code compute_celestial_positions}
         * in {@code packages/engine/gpu/pass_graph_rt.blood}.
         */
        public void computeCelestialPositions(float sunAngle, float sunPathRotationDeg) {
            float sa = normalizeUnitAngle(sunAngle);
            boolean isDay = sa < 0.5f;
            float sha = toShadowAngle(sa);
            double orbitRad = (double) sa * 2.0 * Math.PI;
            double rotRad = Float.isFinite(sunPathRotationDeg) ? Math.toRadians(-sunPathRotationDeg) : 0.0;
            double sx0 = Math.cos(orbitRad) * 100.0;
            double sy0 = Math.sin(orbitRad) * 100.0;
            double sy = sy0 * Math.cos(rotRad);
            double sz = sy0 * Math.sin(rotRad);

            float[] mv = gbufferModelView;
            sunPosition[0] = (float) (mv[0] * sx0 + mv[4] * sy + mv[8] * sz);
            sunPosition[1] = (float) (mv[1] * sx0 + mv[5] * sy + mv[9] * sz);
            sunPosition[2] = (float) (mv[2] * sx0 + mv[6] * sy + mv[10] * sz);
            moonPosition[0] = -sunPosition[0];
            moonPosition[1] = -sunPosition[1];
            moonPosition[2] = -sunPosition[2];
            float[] caster = isDay ? sunPosition : moonPosition;
            shadowLightPosition[0] = caster[0];
            shadowLightPosition[1] = caster[1];
            shadowLightPosition[2] = caster[2];
            upPosition[0] = mv[4] * 100.0f;
            upPosition[1] = mv[5] * 100.0f;
            upPosition[2] = mv[6] * 100.0f;
            this.sunAngle = sa;
            this.shadowAngle = sha;
        }

        /**
         * Computes right-handed OptiFine-compatible orthographic
         * {@link #shadowModelView}, {@link #shadowProjection}, and their inverses
         * using closed-form {@code R_x(90) * R_z(90 - shadowAngle*360) * R_x(-sunPathRotationDeg)}
         * (gimbal-lock free for all {@code sunAngle} in {@code [0, 1]}) and
         * {@code double}-precision grid snapping to {@code intervalSize}
         * ({@code shadowIntervalSize}) in shadow-view space to prevent shadow
         * shimmer as the camera moves.
         *
         * <p>Performs zero heap allocations and guarantees finite output even for
         * degenerate or non-finite arguments.
         */
        public void computeShadowMatrices(
                float sunAngle,
                float sunPathRotationDeg,
                float shadowDistance,
                float intervalSize) {
            float sa = normalizeUnitAngle(sunAngle);
            float sha = toShadowAngle(sa);
            this.sunAngle = sa;
            this.shadowAngle = sha;

            double orbitRad = (double) sha * 2.0 * Math.PI;
            double rotRad = Float.isFinite(sunPathRotationDeg) ? Math.toRadians(-sunPathRotationDeg) : 0.0;
            double ca = Math.cos(orbitRad);
            double sn = Math.sin(orbitRad);
            double cr = Math.cos(rotRad);
            double sr = Math.sin(rotRad);

            // Orthonormal basis rows (r, u, b) with b = light direction (+Z in shadow view) and det = +1.
            float rx = (float) sn;
            float ry = (float) (-ca * cr);
            float rz = (float) (-ca * sr);
            float ux = 0.0f;
            float uy = (float) sr;
            float uz = (float) (-cr);
            float bx = (float) ca;
            float by = (float) (sn * cr);
            float bz = (float) (sn * sr);

            float[] mv = shadowModelView;
            mv[0] = rx; mv[1] = ux; mv[2] = bx; mv[3] = 0.0f;
            mv[4] = ry; mv[5] = uy; mv[6] = by; mv[7] = 0.0f;
            mv[8] = rz; mv[9] = uz; mv[10] = bz; mv[11] = 0.0f;
            mv[15] = 1.0f;

            // Snap camera-relative shadow origin to multiples of intervalSize in shadow-view space
            // using the exact published f32 basis rows and f64 camera coordinates.
            double interval = (Float.isFinite(intervalSize) && intervalSize > 0.0f) ? (double) intervalSize : 0.0;
            double tx = 0.0;
            double ty = 0.0;
            double tz = 0.0;
            if (interval > 0.0) {
                double cx = Double.isFinite(cameraPosition[0]) ? cameraPosition[0] : 0.0;
                double cy = Double.isFinite(cameraPosition[1]) ? cameraPosition[1] : 0.0;
                double cz = Double.isFinite(cameraPosition[2]) ? cameraPosition[2] : 0.0;
                double sx = (double) rx * cx + (double) ry * cy + (double) rz * cz;
                double sy = (double) ux * cx + (double) uy * cy + (double) uz * cz;
                double sz = (double) bx * cx + (double) by * cy + (double) bz * cz;
                tx = snapIntervalResidual(sx, interval);
                ty = snapIntervalResidual(sy, interval);
                tz = snapIntervalResidual(sz, interval);
            }
            mv[12] = (float) tx;
            mv[13] = (float) ty;
            mv[14] = (float) tz;

            // Symmetric diagonal orthographic projection matching math.build_shadow_ortho_snapped.
            double d = (Float.isFinite(shadowDistance) && shadowDistance > 1.0e-6f && shadowDistance < 1.0e12f)
                    ? (double) shadowDistance
                    : (double) DEFAULT_SHADOW_DISTANCE;
            float invD = (float) (1.0 / d);
            Arrays.fill(shadowProjection, 0.0f);
            shadowProjection[0] = invD;
            shadowProjection[5] = invD;
            shadowProjection[10] = -invD;
            shadowProjection[15] = 1.0f;

            invert4x4(shadowModelView, shadowModelViewInverse, invertScratch);
            invert4x4(shadowProjection, shadowProjectionInverse, invertScratch);
        }

        /**
         * Serializes this snapshot deterministically in little-endian byte order
         * into {@code dst[offset .. offset + SERIALIZED_BYTES)}.
         *
         * <p>All padding bytes are explicitly zeroed and NaN payloads are
         * canonicalized via {@link Float#floatToIntBits(float)} and
         * {@link Double#doubleToLongBits(double)}. Performs zero heap allocations.
         *
         * @return {@link #SERIALIZED_BYTES} ({@value #SERIALIZED_BYTES}).
         * @throws IllegalArgumentException if {@code dst} is {@code null},
         *         {@code offset < 0}, or {@code dst.length - offset < SERIALIZED_BYTES}.
         */
        public int serializeToLittleEndian(byte[] dst, int offset) {
            validateSlice(dst, offset, SERIALIZED_BYTES, "dst");
            putIntLe(dst, offset + OFF_MAGIC, UNIFORMS_MAGIC);
            putShortLe(dst, offset + OFF_VERSION, UNIFORMS_VERSION);
            putShortLe(dst, offset + OFF_FIELD_COUNT, UNIFORMS_FIELD_COUNT);
            putIntLe(dst, offset + OFF_TOTAL_BYTES, SERIALIZED_BYTES);
            putIntLe(dst, offset + OFF_FLAGS, hasCommittedFrame ? FLAG_HAS_PREVIOUS : 0);

            serializeStd140Block(dst, offset + OFF_STD_UBO);

            putDoubleLe(dst, offset + OFF_EXT_CAMERA_POS_F64, cameraPosition[0]);
            putDoubleLe(dst, offset + OFF_EXT_CAMERA_POS_F64 + 8, cameraPosition[1]);
            putDoubleLe(dst, offset + OFF_EXT_CAMERA_POS_F64 + 16, cameraPosition[2]);
            putDoubleLe(dst, offset + OFF_EXT_PREV_CAMERA_POS_F64, previousCameraPosition[0]);
            putDoubleLe(dst, offset + OFF_EXT_PREV_CAMERA_POS_F64 + 8, previousCameraPosition[1]);
            putDoubleLe(dst, offset + OFF_EXT_PREV_CAMERA_POS_F64 + 16, previousCameraPosition[2]);
            putFloatLe(dst, offset + OFF_EXT_SCREEN_BRIGHTNESS, screenBrightness);
            putIntLe(dst, offset + OFF_EXT_HELD_ITEM_ID, heldItemId);
            putIntLe(dst, offset + OFF_EXT_HELD_BLOCK_LIGHT, heldBlockLightValue);
            putIntLe(dst, offset + OFF_EXT_HELD_ITEM_ID_2, heldItemId2);
            putIntLe(dst, offset + OFF_EXT_HELD_BLOCK_LIGHT_2, heldBlockLightValue2);
            putIntLe(dst, offset + OFF_EXT_MOON_PHASE, moonPhase);
            putIntLe(dst, offset + OFF_EXT_DIMENSION_ID, dimensionId);
            putIntLe(dst, offset + OFF_EXT_PAD0, 0);
            return SERIALIZED_BYTES;
        }

        /**
         * Serializes only the 896-byte {@code std140} {@code StdUniformFrame}
         * block matching {@code pack_std_uniform_frame_std140} in
         * {@code packages/engine/gpu/pass_graph_rt.blood}.
         *
         * @return {@link #STD_UBO_BYTES} ({@value #STD_UBO_BYTES}).
         */
        public int serializeStd140Block(byte[] dst, int offset) {
            validateSlice(dst, offset, STD_UBO_BYTES, "dst");
            putMat4Le(dst, offset + STD_OFF_GBUFFER_MODEL_VIEW, gbufferModelView);
            putMat4Le(dst, offset + STD_OFF_GBUFFER_MODEL_VIEW_INV, gbufferModelViewInverse);
            putMat4Le(dst, offset + STD_OFF_GBUFFER_PROJECTION, gbufferProjection);
            putMat4Le(dst, offset + STD_OFF_GBUFFER_PROJECTION_INV, gbufferProjectionInverse);
            putMat4Le(dst, offset + STD_OFF_GBUFFER_PREV_MODEL_VIEW, gbufferPreviousModelView);
            putMat4Le(dst, offset + STD_OFF_GBUFFER_PREV_PROJECTION, gbufferPreviousProjection);
            putMat4Le(dst, offset + STD_OFF_SHADOW_MODEL_VIEW, shadowModelView);
            putMat4Le(dst, offset + STD_OFF_SHADOW_PROJECTION, shadowProjection);
            putMat4Le(dst, offset + STD_OFF_SHADOW_MODEL_VIEW_INV, shadowModelViewInverse);
            putMat4Le(dst, offset + STD_OFF_SHADOW_PROJECTION_INV, shadowProjectionInverse);

            putVec3PaddedLe(dst, offset + STD_OFF_SUN_POSITION, sunPosition[0], sunPosition[1], sunPosition[2]);
            putVec3PaddedLe(dst, offset + STD_OFF_MOON_POSITION, moonPosition[0], moonPosition[1], moonPosition[2]);
            putVec3PaddedLe(
                    dst,
                    offset + STD_OFF_SHADOW_LIGHT_POSITION,
                    shadowLightPosition[0],
                    shadowLightPosition[1],
                    shadowLightPosition[2]);
            putVec3PaddedLe(dst, offset + STD_OFF_UP_POSITION, upPosition[0], upPosition[1], upPosition[2]);
            putVec3PaddedLe(
                    dst,
                    offset + STD_OFF_CAMERA_POSITION,
                    (float) cameraPosition[0],
                    (float) cameraPosition[1],
                    (float) cameraPosition[2]);
            putVec3PaddedLe(
                    dst,
                    offset + STD_OFF_PREV_CAMERA_POSITION,
                    (float) previousCameraPosition[0],
                    (float) previousCameraPosition[1],
                    (float) previousCameraPosition[2]);

            putFloatLe(dst, offset + STD_OFF_ENTITY_COLOR, entityColor[0]);
            putFloatLe(dst, offset + STD_OFF_ENTITY_COLOR + 4, entityColor[1]);
            putFloatLe(dst, offset + STD_OFF_ENTITY_COLOR + 8, entityColor[2]);
            putFloatLe(dst, offset + STD_OFF_ENTITY_COLOR + 12, entityColor[3]);

            putVec3PaddedLe(dst, offset + STD_OFF_FOG_COLOR, fogColor[0], fogColor[1], fogColor[2]);
            putVec3PaddedLe(dst, offset + STD_OFF_SKY_COLOR, skyColor[0], skyColor[1], skyColor[2]);

            putFloatLe(dst, offset + STD_OFF_VIEW_WIDTH, viewWidth);
            putFloatLe(dst, offset + STD_OFF_VIEW_HEIGHT, viewHeight);
            putFloatLe(dst, offset + STD_OFF_ASPECT_RATIO, aspectRatio);
            putFloatLe(dst, offset + STD_OFF_ALPHA_TEST_REF, alphaTestRef);
            putFloatLe(dst, offset + STD_OFF_FRAME_TIME, frameTime);
            putFloatLe(dst, offset + STD_OFF_FRAME_TIME_COUNTER, frameTimeCounter);
            putIntLe(dst, offset + STD_OFF_FRAME_COUNTER, frameCounter);
            putIntLe(dst, offset + STD_OFF_WORLD_TIME, worldTime);
            putIntLe(dst, offset + STD_OFF_WORLD_DAY, worldDay);
            putIntLe(dst, offset + STD_OFF_IS_EYE_IN_WATER, isEyeInWater);
            putFloatLe(dst, offset + STD_OFF_EYE_ALTITUDE, (float) cameraPosition[1]);
            putFloatLe(dst, offset + STD_OFF_RAIN_STRENGTH, rainStrength);
            putFloatLe(dst, offset + STD_OFF_WETNESS, wetness);
            putFloatLe(dst, offset + STD_OFF_NEAR, near);
            putFloatLe(dst, offset + STD_OFF_FAR, far);
            putFloatLe(dst, offset + STD_OFF_CENTER_DEPTH_SMOOTH, centerDepthSmooth);
            putFloatLe(dst, offset + STD_OFF_NIGHT_VISION, nightVision);
            putFloatLe(dst, offset + STD_OFF_BLINDNESS, blindness);
            putFloatLe(dst, offset + STD_OFF_DARKNESS_FACTOR, darknessFactor);
            putFloatLe(dst, offset + STD_OFF_SUN_ANGLE, sunAngle);
            putFloatLe(dst, offset + STD_OFF_SHADOW_ANGLE, shadowAngle);
            putFloatLe(dst, offset + STD_OFF_FOG_START, fogStart);
            putFloatLe(dst, offset + STD_OFF_FOG_END, fogEnd);
            putIntLe(dst, offset + STD_OFF_PAD0, 0);

            putIntLe(dst, offset + STD_OFF_EYE_BRIGHTNESS, eyeBrightness[0]);
            putIntLe(dst, offset + STD_OFF_EYE_BRIGHTNESS + 4, eyeBrightness[1]);
            putIntLe(dst, offset + STD_OFF_EYE_BRIGHTNESS_SMOOTH, eyeBrightnessSmooth[0]);
            putIntLe(dst, offset + STD_OFF_EYE_BRIGHTNESS_SMOOTH + 4, eyeBrightnessSmooth[1]);
            return STD_UBO_BYTES;
        }

        /**
         * Reads a payload previously produced by {@link #serializeToLittleEndian(byte[], int)}
         * into this instance after validating header magic, version, field count,
         * and total byte length. Performs zero heap allocations.
         */
        public void deserializeFromLittleEndian(byte[] src, int offset) {
            validateSlice(src, offset, SERIALIZED_BYTES, "src");
            int magic = getIntLe(src, offset + OFF_MAGIC);
            if (magic != UNIFORMS_MAGIC) {
                throw new IllegalArgumentException(
                        "Invalid uniform payload magic: 0x" + Integer.toHexString(magic));
            }
            int version = getUnsignedShortLe(src, offset + OFF_VERSION);
            if (version != UNIFORMS_VERSION) {
                throw new IllegalArgumentException("Unsupported uniform payload version: " + version);
            }
            int fieldCount = getUnsignedShortLe(src, offset + OFF_FIELD_COUNT);
            if (fieldCount != UNIFORMS_FIELD_COUNT) {
                throw new IllegalArgumentException("Unexpected uniform field count: " + fieldCount);
            }
            int totalBytes = getIntLe(src, offset + OFF_TOTAL_BYTES);
            if (totalBytes != SERIALIZED_BYTES) {
                throw new IllegalArgumentException("Unexpected uniform payload size: " + totalBytes);
            }
            int flags = getIntLe(src, offset + OFF_FLAGS);
            int std = offset + OFF_STD_UBO;

            getMat4Le(src, std + STD_OFF_GBUFFER_MODEL_VIEW, gbufferModelView);
            getMat4Le(src, std + STD_OFF_GBUFFER_MODEL_VIEW_INV, gbufferModelViewInverse);
            getMat4Le(src, std + STD_OFF_GBUFFER_PROJECTION, gbufferProjection);
            getMat4Le(src, std + STD_OFF_GBUFFER_PROJECTION_INV, gbufferProjectionInverse);
            getMat4Le(src, std + STD_OFF_GBUFFER_PREV_MODEL_VIEW, gbufferPreviousModelView);
            getMat4Le(src, std + STD_OFF_GBUFFER_PREV_PROJECTION, gbufferPreviousProjection);
            getMat4Le(src, std + STD_OFF_SHADOW_MODEL_VIEW, shadowModelView);
            getMat4Le(src, std + STD_OFF_SHADOW_PROJECTION, shadowProjection);
            getMat4Le(src, std + STD_OFF_SHADOW_MODEL_VIEW_INV, shadowModelViewInverse);
            getMat4Le(src, std + STD_OFF_SHADOW_PROJECTION_INV, shadowProjectionInverse);

            getVec3Le(src, std + STD_OFF_SUN_POSITION, sunPosition);
            getVec3Le(src, std + STD_OFF_MOON_POSITION, moonPosition);
            getVec3Le(src, std + STD_OFF_SHADOW_LIGHT_POSITION, shadowLightPosition);
            getVec3Le(src, std + STD_OFF_UP_POSITION, upPosition);
            entityColor[0] = getFloatLe(src, std + STD_OFF_ENTITY_COLOR);
            entityColor[1] = getFloatLe(src, std + STD_OFF_ENTITY_COLOR + 4);
            entityColor[2] = getFloatLe(src, std + STD_OFF_ENTITY_COLOR + 8);
            entityColor[3] = getFloatLe(src, std + STD_OFF_ENTITY_COLOR + 12);
            getVec3Le(src, std + STD_OFF_FOG_COLOR, fogColor);
            getVec3Le(src, std + STD_OFF_SKY_COLOR, skyColor);

            viewWidth = getFloatLe(src, std + STD_OFF_VIEW_WIDTH);
            viewHeight = getFloatLe(src, std + STD_OFF_VIEW_HEIGHT);
            aspectRatio = getFloatLe(src, std + STD_OFF_ASPECT_RATIO);
            alphaTestRef = getFloatLe(src, std + STD_OFF_ALPHA_TEST_REF);
            frameTime = getFloatLe(src, std + STD_OFF_FRAME_TIME);
            frameTimeCounter = getFloatLe(src, std + STD_OFF_FRAME_TIME_COUNTER);
            frameCounter = getIntLe(src, std + STD_OFF_FRAME_COUNTER);
            worldTime = getIntLe(src, std + STD_OFF_WORLD_TIME);
            worldDay = getIntLe(src, std + STD_OFF_WORLD_DAY);
            isEyeInWater = getIntLe(src, std + STD_OFF_IS_EYE_IN_WATER);
            rainStrength = getFloatLe(src, std + STD_OFF_RAIN_STRENGTH);
            wetness = getFloatLe(src, std + STD_OFF_WETNESS);
            near = getFloatLe(src, std + STD_OFF_NEAR);
            far = getFloatLe(src, std + STD_OFF_FAR);
            centerDepthSmooth = getFloatLe(src, std + STD_OFF_CENTER_DEPTH_SMOOTH);
            nightVision = getFloatLe(src, std + STD_OFF_NIGHT_VISION);
            blindness = getFloatLe(src, std + STD_OFF_BLINDNESS);
            darknessFactor = getFloatLe(src, std + STD_OFF_DARKNESS_FACTOR);
            sunAngle = getFloatLe(src, std + STD_OFF_SUN_ANGLE);
            shadowAngle = getFloatLe(src, std + STD_OFF_SHADOW_ANGLE);
            fogStart = getFloatLe(src, std + STD_OFF_FOG_START);
            fogEnd = getFloatLe(src, std + STD_OFF_FOG_END);
            eyeBrightness[0] = getIntLe(src, std + STD_OFF_EYE_BRIGHTNESS);
            eyeBrightness[1] = getIntLe(src, std + STD_OFF_EYE_BRIGHTNESS + 4);
            eyeBrightnessSmooth[0] = getIntLe(src, std + STD_OFF_EYE_BRIGHTNESS_SMOOTH);
            eyeBrightnessSmooth[1] = getIntLe(src, std + STD_OFF_EYE_BRIGHTNESS_SMOOTH + 4);
            eyeBrightnessSmoothBlock = eyeBrightnessSmooth[0];
            eyeBrightnessSmoothSky = eyeBrightnessSmooth[1];

            cameraPosition[0] = getDoubleLe(src, offset + OFF_EXT_CAMERA_POS_F64);
            cameraPosition[1] = getDoubleLe(src, offset + OFF_EXT_CAMERA_POS_F64 + 8);
            cameraPosition[2] = getDoubleLe(src, offset + OFF_EXT_CAMERA_POS_F64 + 16);
            previousCameraPosition[0] = getDoubleLe(src, offset + OFF_EXT_PREV_CAMERA_POS_F64);
            previousCameraPosition[1] = getDoubleLe(src, offset + OFF_EXT_PREV_CAMERA_POS_F64 + 8);
            previousCameraPosition[2] = getDoubleLe(src, offset + OFF_EXT_PREV_CAMERA_POS_F64 + 16);
            screenBrightness = getFloatLe(src, offset + OFF_EXT_SCREEN_BRIGHTNESS);
            heldItemId = getIntLe(src, offset + OFF_EXT_HELD_ITEM_ID);
            heldBlockLightValue = getIntLe(src, offset + OFF_EXT_HELD_BLOCK_LIGHT);
            heldItemId2 = getIntLe(src, offset + OFF_EXT_HELD_ITEM_ID_2);
            heldBlockLightValue2 = getIntLe(src, offset + OFF_EXT_HELD_BLOCK_LIGHT_2);
            moonPhase = getIntLe(src, offset + OFF_EXT_MOON_PHASE);
            dimensionId = getIntLe(src, offset + OFF_EXT_DIMENSION_ID);
            hasCommittedFrame = (flags & FLAG_HAS_PREVIOUS) != 0;
        }
    }

    // -----------------------------------------------------------------------
    // Minimal OpenGL callback interface and reflective LWJGL 3 / 2 bindings
    // -----------------------------------------------------------------------

    /**
     * Minimal OpenGL state callback interface. Instances must be called on the
     * active OpenGL context thread.
     */
    public interface GlCallbacks {
        /** Binds {@code framebuffer} to {@code target} (e.g. {@link #GL_FRAMEBUFFER}). */
        void bindFramebuffer(int target, int framebuffer);

        /** Sets active MRT draw buffers ({@code glDrawBuffers}). */
        void drawBuffers(int[] buffers);

        /** Installs shader program {@code program} ({@code 0} unbinds). */
        void useProgram(int program);

        /** Sets the viewport rectangle. */
        void viewport(int x, int y, int width, int height);

        /** Selects active texture unit (e.g. {@code GL_TEXTURE0 + unit}). */
        void activeTexture(int textureUnit);

        /** Binds {@code texture} to {@link #GL_TEXTURE_2D}. */
        void bindTexture2D(int texture);

        /** Copies the depth attachment from {@code srcFbo} into {@code dstFbo} using nearest filtering. */
        void blitDepth(int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight);

        /** Returns the currently bound draw framebuffer name ({@link #GL_DRAW_FRAMEBUFFER_BINDING}). */
        int getBoundFramebuffer();

        /** Returns the currently bound read framebuffer name ({@link #GL_READ_FRAMEBUFFER_BINDING}). */
        default int getBoundReadFramebuffer() {
            return getBoundFramebuffer();
        }

        /** Allocates a new framebuffer object name, or returns {@code 0} when unsupported. */
        default int genFramebuffer() {
            return 0;
        }

        /** Deletes a framebuffer object previously allocated by {@link #genFramebuffer()}. */
        default void deleteFramebuffer(int framebuffer) {
        }

        /**
         * Attaches a 2D texture to {@code attachment} (such as {@link #GL_DEPTH_ATTACHMENT}) on
         * the framebuffer currently bound to {@code target}.
         */
        default void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        }

        /** Returns the currently installed shader program name. */
        int getBoundProgram();

        /**
         * Reads the current viewport {@code [x, y, width, height]} into {@code out4}.
         * Returns {@code false} when unavailable so the bridge falls back to its
         * configured viewport size.
         */
        default boolean getViewport(int[] out4) {
            return false;
        }

        /**
         * Returns the uniform location of {@code name} in {@code program}, or
         * {@code -1} when absent or unsupported.
         */
        default int getUniformLocation(int program, String name) {
            return -1;
        }

        /**
         * Uploads {@code count} column-major 4x4 matrices from {@code matrices}
         * (length {@code >= count * 16}) to uniform {@code location}
         * ({@code glUniformMatrix4fv}).
         */
        default void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
        }

        /** Uploads a scalar {@code int} uniform ({@code glUniform1i}). */
        default void uniform1i(int location, int value) {
        }

        /** Uploads a two-component {@code ivec2} uniform ({@code glUniform2i}). */
        default void uniform2i(int location, int v0, int v1) {
        }

        /** Uploads a scalar {@code float} uniform ({@code glUniform1f}). */
        default void uniform1f(int location, float value) {
        }

        /** Uploads a {@code vec3} uniform ({@code glUniform3f}). */
        default void uniform3f(int location, float x, float y, float z) {
        }

        /** Uploads a {@code vec4} uniform ({@code glUniform4f}). */
        default void uniform4f(int location, float x, float y, float z, float w) {
        }

        /** Uploads a single column-major 3x3 matrix uniform ({@code glUniformMatrix3fv}). */
        default void uniformMatrix3fv(int location, boolean transpose, float[] mat9) {
        }

        /** Returns {@code true} when optional state-query and clear callbacks below are supported. */
        default boolean hasExtendedGlOps() {
            return false;
        }

        /** Sets the clear color ({@code glClearColor}). */
        default void clearColor(float r, float g, float b, float a) {
        }

        /** Sets the clear depth ({@code glClearDepth}). */
        default void clearDepth(double depth) {
        }

        /** Clears the specified buffers ({@code glClear}). */
        default void clear(int mask) {
        }

        /** Sets the RGBA write mask ({@code glColorMask}). */
        default void colorMask(boolean r, boolean g, boolean b, boolean a) {
        }

        /** Sets the depth write mask ({@code glDepthMask}). */
        default void depthMask(boolean flag) {
        }

        /** Enables or disables a GL capability ({@code glEnable}/{@code glDisable}). */
        default void setGlCapEnabled(int cap, boolean enabled) {
        }

        /** Returns whether a GL capability is enabled ({@code glIsEnabled}). */
        default boolean isGlCapEnabled(int cap) {
            return false;
        }

        /**
         * Returns {@code true} when indexed GL capability queries and toggles
         * ({@link #isGlCapEnabledIndexed}, {@link #setGlCapEnabledIndexed}) are supported by this
         * binding and active context. Defaults to {@code false} so callers fall back to scalar
         * capability operations.
         */
        default boolean supportsIndexedGlCaps() {
            return false;
        }

        /**
         * Returns whether an indexed GL capability is enabled ({@code glIsEnabledi} or
         * {@code GL_EXT_draw_buffers2}). Callers must check {@link #supportsIndexedGlCaps()} first.
         */
        default boolean isGlCapEnabledIndexed(int cap, int index) {
            throw new UnsupportedOperationException("Indexed GL capability queries are unsupported");
        }

        /**
         * Enables or disables an indexed GL capability ({@code glEnablei}/{@code glDisablei} or
         * {@code GL_EXT_draw_buffers2}). Callers must check {@link #supportsIndexedGlCaps()} first.
         */
        default void setGlCapEnabledIndexed(int cap, int index, boolean enabled) {
            throw new UnsupportedOperationException("Indexed GL capability toggles are unsupported");
        }

        /** Reads the current 4-component color write mask into {@code out4}. */
        default void getColorWriteMask(boolean[] out4) {
        }

        /** Reads the current depth write mask ({@code GL_DEPTH_WRITEMASK}). */
        default boolean getDepthWriteMask() {
            return true;
        }

        /** Reads the current 4-component clear color into {@code out4}. */
        default void getClearColor(float[] out4) {
        }

        /** Reads the current clear depth ({@code GL_DEPTH_CLEAR_VALUE}). */
        default double getClearDepth() {
            return 1.0d;
        }

        /** Reads an integer GL state parameter ({@code glGetInteger}). */
        default int getGlInteger(int pname) {
            return 0;
        }

        /**
         * Reads {@code GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE} for {@code attachment} on {@code target},
         * or returns {@code -1} when attachment probing is unsupported.
         */
        default int getFramebufferAttachmentObjectType(int target, int attachment) {
            return -1;
        }

        /** Allocates a new texture object name, or returns {@code 0} when unsupported. */
        default int genTexture() {
            return 0;
        }

        /** Deletes a texture object previously allocated by {@link #genTexture()}. */
        default void deleteTexture(int texture) {
        }

        /** Uploads a 2D texture image ({@code glTexImage2D}, border {@code 0}) from a direct buffer. */
        default void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels) {
        }

        /** Sets an integer texture parameter ({@code glTexParameteri}). */
        default void texParameteri(int target, int pname, int param) {
        }

        /** Sets an integer pixel storage mode ({@code glPixelStorei}). */
        default void pixelStorei(int pname, int param) {
        }

        /** Queries an integer texture-level parameter ({@code glGetTexLevelParameteri}), or {@code 0}. */
        default int getTexLevelParameteri(int target, int level, int pname) {
            return 0;
        }

        /** Allocates a new vertex array object name, or returns {@code 0} when unsupported. */
        default int genVertexArray() {
            return 0;
        }

        /** Deletes a vertex array object previously allocated by {@link #genVertexArray()}. */
        default void deleteVertexArray(int vao) {
        }

        /** Binds a vertex array object ({@code glBindVertexArray}). */
        default void bindVertexArray(int vao) {
        }

        /** Allocates a new buffer object name, or returns {@code 0} when unsupported. */
        default int genBuffer() {
            return 0;
        }

        /** Deletes a buffer object previously allocated by {@link #genBuffer()}. */
        default void deleteBuffer(int buffer) {
        }

        /** Binds a buffer object to {@code target} ({@code glBindBuffer}). */
        default void bindBuffer(int target, int buffer) {
        }

        /** Uploads buffer storage ({@code glBufferData}) from a direct buffer. */
        default void bufferData(int target, ByteBuffer data, int usage) {
        }

        /** Enables a generic vertex attribute array ({@code glEnableVertexAttribArray}). */
        default void enableVertexAttribArray(int index) {
        }

        /** Defines a floating-point generic vertex attribute pointer ({@code glVertexAttribPointer}). */
        default void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset) {
        }

        /** Sets a constant 4-float generic vertex attribute ({@code glVertexAttrib4f}). */
        default void vertexAttrib4f(int index, float x, float y, float z, float w) {
        }

        /** Draws primitives from enabled array data ({@code glDrawArrays}). */
        default void drawArrays(int mode, int first, int count) {
        }
    }

    private static final class AuxGlHandles {
        private static final int IDX_MODE_NONE = 0;
        private static final int IDX_MODE_CORE = 1;
        private static final int IDX_MODE_EXT = 2;
        private static final MethodType IDX_QUERY_TYPE = MethodType.methodType(boolean.class, int.class, int.class);
        private static final MethodType IDX_TOGGLE_TYPE = MethodType.methodType(void.class, int.class, int.class);

        final MethodHandle glUniform2i;
        final MethodHandle glGenTextures;
        final MethodHandle glDeleteTextures;
        final MethodHandle glTexImage2D;
        final MethodHandle glTexParameteri;
        final MethodHandle glPixelStorei;
        final MethodHandle glGetTexLevelParameteri;
        final MethodHandle glGetTexLevelParameteriv;
        final MethodHandle glGenVertexArrays;
        final MethodHandle glDeleteVertexArrays;
        final MethodHandle glBindVertexArray;
        final MethodHandle glGenBuffers;
        final MethodHandle glDeleteBuffers;
        final MethodHandle glBindBuffer;
        final MethodHandle glBufferData;
        final MethodHandle glEnableVertexAttribArray;
        final MethodHandle glVertexAttribPointer;
        final MethodHandle glVertexAttrib4f;
        final MethodHandle glDrawArrays;
        final MethodHandle coreIsEnabledi;
        final MethodHandle coreEnablei;
        final MethodHandle coreDisablei;
        final MethodHandle extIsEnabledi;
        final MethodHandle extEnablei;
        final MethodHandle extDisablei;
        final MethodHandle getCapabilities;
        final MethodHandle hasCoreIndexedCap;
        final MethodHandle hasExtIndexedCap;
        final boolean hasTextureOps;
        final boolean hasMeshOps;
        final int[] texLevelScratch = new int[1];

        private AuxGlHandles(
                MethodHandle glUniform2i,
                MethodHandle glGenTextures,
                MethodHandle glDeleteTextures,
                MethodHandle glTexImage2D,
                MethodHandle glTexParameteri,
                MethodHandle glPixelStorei,
                MethodHandle glGetTexLevelParameteri,
                MethodHandle glGetTexLevelParameteriv,
                MethodHandle glGenVertexArrays,
                MethodHandle glDeleteVertexArrays,
                MethodHandle glBindVertexArray,
                MethodHandle glGenBuffers,
                MethodHandle glDeleteBuffers,
                MethodHandle glBindBuffer,
                MethodHandle glBufferData,
                MethodHandle glEnableVertexAttribArray,
                MethodHandle glVertexAttribPointer,
                MethodHandle glVertexAttrib4f,
                MethodHandle glDrawArrays,
                MethodHandle coreIsEnabledi,
                MethodHandle coreEnablei,
                MethodHandle coreDisablei,
                MethodHandle extIsEnabledi,
                MethodHandle extEnablei,
                MethodHandle extDisablei,
                MethodHandle getCapabilities,
                MethodHandle hasCoreIndexedCap,
                MethodHandle hasExtIndexedCap) {
            this.glUniform2i = glUniform2i;
            this.glGenTextures = glGenTextures;
            this.glDeleteTextures = glDeleteTextures;
            this.glTexImage2D = glTexImage2D;
            this.glTexParameteri = glTexParameteri;
            this.glPixelStorei = glPixelStorei;
            this.glGetTexLevelParameteri = glGetTexLevelParameteri;
            this.glGetTexLevelParameteriv = glGetTexLevelParameteriv;
            this.glGenVertexArrays = glGenVertexArrays;
            this.glDeleteVertexArrays = glDeleteVertexArrays;
            this.glBindVertexArray = glBindVertexArray;
            this.glGenBuffers = glGenBuffers;
            this.glDeleteBuffers = glDeleteBuffers;
            this.glBindBuffer = glBindBuffer;
            this.glBufferData = glBufferData;
            this.glEnableVertexAttribArray = glEnableVertexAttribArray;
            this.glVertexAttribPointer = glVertexAttribPointer;
            this.glVertexAttrib4f = glVertexAttrib4f;
            this.glDrawArrays = glDrawArrays;
            this.coreIsEnabledi = coreIsEnabledi;
            this.coreEnablei = coreEnablei;
            this.coreDisablei = coreDisablei;
            this.extIsEnabledi = extIsEnabledi;
            this.extEnablei = extEnablei;
            this.extDisablei = extDisablei;
            this.getCapabilities = getCapabilities;
            this.hasCoreIndexedCap = hasCoreIndexedCap;
            this.hasExtIndexedCap = hasExtIndexedCap;
            this.hasTextureOps = glGenTextures != null && glDeleteTextures != null
                    && glTexImage2D != null && glTexParameteri != null;
            this.hasMeshOps = glGenVertexArrays != null && glDeleteVertexArrays != null
                    && glBindVertexArray != null && glGenBuffers != null
                    && glDeleteBuffers != null && glBindBuffer != null
                    && glBufferData != null && glEnableVertexAttribArray != null
                    && glVertexAttribPointer != null && glDrawArrays != null;
        }

        static AuxGlHandles bind(
                MethodHandles.Lookup pub, Class<?> gl11, Class<?> gl15, Class<?> gl20, Class<?> gl30,
                Class<?> extDrawBuffers2, Class<?> capsOwner, String coreCapField, String extCapField,
                boolean allowTexLevelIvArray) {
            MethodType intVoid = MethodType.methodType(int.class);
            MethodType voidInt = MethodType.methodType(void.class, int.class);
            MethodType voidIntInt = MethodType.methodType(void.class, int.class, int.class);
            MethodType voidInt3 = MethodType.methodType(void.class, int.class, int.class, int.class);
            MethodHandle uni2i = findStaticOptional(pub, gl20, "glUniform2i", voidInt3);
            MethodHandle genTex = findStaticOptional(pub, gl11, "glGenTextures", intVoid);
            MethodHandle delTex = findStaticOptional(pub, gl11, "glDeleteTextures", voidInt);
            MethodHandle texImg = findStaticOptional(
                    pub, gl11, "glTexImage2D",
                    MethodType.methodType(
                            void.class,
                            int.class, int.class, int.class, int.class,
                            int.class, int.class, int.class, int.class, ByteBuffer.class));
            MethodHandle texParam = findStaticOptional(pub, gl11, "glTexParameteri", voidInt3);
            MethodHandle pixelStore = findStaticOptional(pub, gl11, "glPixelStorei", voidIntInt);
            MethodHandle texLvlI = findStaticOptional(
                    pub, gl11, "glGetTexLevelParameteri",
                    MethodType.methodType(int.class, int.class, int.class, int.class));
            MethodHandle texLvlIv = allowTexLevelIvArray
                    ? findStaticOptional(
                            pub, gl11, "glGetTexLevelParameteriv",
                            MethodType.methodType(void.class, int.class, int.class, int.class, int[].class))
                    : null;
            MethodHandle genVao = gl30 != null ? findStaticOptional(pub, gl30, "glGenVertexArrays", intVoid) : null;
            MethodHandle delVao = gl30 != null ? findStaticOptional(pub, gl30, "glDeleteVertexArrays", voidInt) : null;
            MethodHandle bindVao = gl30 != null ? findStaticOptional(pub, gl30, "glBindVertexArray", voidInt) : null;
            MethodHandle genBuf = gl15 != null ? findStaticOptional(pub, gl15, "glGenBuffers", intVoid) : null;
            MethodHandle delBuf = gl15 != null ? findStaticOptional(pub, gl15, "glDeleteBuffers", voidInt) : null;
            MethodHandle bindBuf = gl15 != null ? findStaticOptional(pub, gl15, "glBindBuffer", voidIntInt) : null;
            MethodHandle bufData = gl15 != null
                    ? findStaticOptional(
                            pub, gl15, "glBufferData",
                            MethodType.methodType(void.class, int.class, ByteBuffer.class, int.class))
                    : null;
            MethodHandle enAttr = findStaticOptional(pub, gl20, "glEnableVertexAttribArray", voidInt);
            MethodHandle attrPtr = findStaticOptional(
                    pub, gl20, "glVertexAttribPointer",
                    MethodType.methodType(
                            void.class, int.class, int.class, int.class, boolean.class, int.class, long.class));
            MethodHandle attr4f = findStaticOptional(
                    pub, gl20, "glVertexAttrib4f",
                    MethodType.methodType(void.class, int.class, float.class, float.class, float.class, float.class));
            MethodHandle drawArr = findStaticOptional(pub, gl11, "glDrawArrays", voidInt3);
            MethodHandle cIs = gl30 != null ? findStaticOptional(pub, gl30, "glIsEnabledi", IDX_QUERY_TYPE) : null;
            MethodHandle cEn = gl30 != null ? findStaticOptional(pub, gl30, "glEnablei", IDX_TOGGLE_TYPE) : null;
            MethodHandle cDis = gl30 != null ? findStaticOptional(pub, gl30, "glDisablei", IDX_TOGGLE_TYPE) : null;
            if (cIs == null || cEn == null || cDis == null) {
                cIs = null;
                cEn = null;
                cDis = null;
            }
            MethodHandle eIs = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glIsEnabledIndexedEXT", IDX_QUERY_TYPE) : null;
            MethodHandle eEn = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glEnableIndexedEXT", IDX_TOGGLE_TYPE) : null;
            MethodHandle eDis = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glDisableIndexedEXT", IDX_TOGGLE_TYPE) : null;
            if (eIs == null || eEn == null || eDis == null) {
                eIs = null;
                eEn = null;
                eDis = null;
            }
            MethodHandle getCaps = null;
            MethodHandle coreCap = null;
            MethodHandle extCap = null;
            if ((cIs != null || eIs != null) && capsOwner != null) {
                try {
                    Method m = capsOwner.getMethod("getCapabilities");
                    Class<?> capsClass = m.getReturnType();
                    if (Modifier.isStatic(m.getModifiers()) && capsClass != void.class && !capsClass.isPrimitive()) {
                        getCaps = pub.findStatic(capsOwner, "getCapabilities", MethodType.methodType(capsClass))
                                .asType(MethodType.methodType(Object.class));
                        if (cIs != null && coreCapField != null) {
                            coreCap = findBooleanGetterOptional(pub, capsClass, coreCapField);
                        }
                        if (eIs != null && extCapField != null) {
                            extCap = findBooleanGetterOptional(pub, capsClass, extCapField);
                        }
                    }
                } catch (NoSuchMethodException | IllegalAccessException | WrongMethodTypeException | LinkageError ignored) {
                    getCaps = null;
                }
                if (getCaps == null || (coreCap == null && extCap == null)) {
                    cIs = null;
                    cEn = null;
                    cDis = null;
                    eIs = null;
                    eEn = null;
                    eDis = null;
                    getCaps = null;
                    coreCap = null;
                    extCap = null;
                }
            }
            return new AuxGlHandles(
                    uni2i, genTex, delTex, texImg, texParam, pixelStore, texLvlI, texLvlIv,
                    genVao, delVao, bindVao, genBuf, delBuf, bindBuf, bufData, enAttr, attrPtr, attr4f, drawArr,
                    cIs, cEn, cDis, eIs, eEn, eDis, getCaps, coreCap, extCap);
        }

        private static MethodHandle findBooleanGetterOptional(
                MethodHandles.Lookup pub, Class<?> owner, String fieldName) {
            try {
                return pub.findGetter(owner, fieldName, boolean.class)
                        .asType(MethodType.methodType(boolean.class, Object.class));
            } catch (NoSuchFieldException | IllegalAccessException | WrongMethodTypeException | LinkageError e) {
                return null;
            }
        }

        void uniform2i(int location, int v0, int v1, HostDiagRing diag, String prefix) {
            if (glUniform2i == null || location < 0) {
                return;
            }
            try {
                glUniform2i.invokeExact(location, v0, v1);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glUniform2i", t);
            }
        }

        int genTexture(HostDiagRing diag, String prefix) {
            if (!hasTextureOps) {
                return 0;
            }
            try {
                return (int) glGenTextures.invokeExact();
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glGenTextures", t);
            }
        }

        void deleteTexture(int texture, HostDiagRing diag, String prefix) {
            if (glDeleteTextures == null || texture <= 0) {
                return;
            }
            try {
                glDeleteTextures.invokeExact(texture);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glDeleteTextures", t);
            }
        }

        void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels, HostDiagRing diag, String prefix) {
            if (glTexImage2D == null) {
                return;
            }
            try {
                glTexImage2D.invokeExact(target, level, internalFormat, width, height, 0, format, type, pixels);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glTexImage2D", t);
            }
        }

        void texParameteri(int target, int pname, int param, HostDiagRing diag, String prefix) {
            if (glTexParameteri == null) {
                return;
            }
            try {
                glTexParameteri.invokeExact(target, pname, param);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glTexParameteri", t);
            }
        }

        void pixelStorei(int pname, int param, HostDiagRing diag, String prefix) {
            if (glPixelStorei == null) {
                return;
            }
            try {
                glPixelStorei.invokeExact(pname, param);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glPixelStorei", t);
            }
        }

        void bindBuffer(int target, int buffer, HostDiagRing diag, String prefix) {
            if (glBindBuffer == null) {
                return;
            }
            try {
                glBindBuffer.invokeExact(target, buffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glBindBuffer", t);
            }
        }

        void vertexAttrib4f(int index, float x, float y, float z, float w, HostDiagRing diag, String prefix) {
            if (glVertexAttrib4f == null || index < 0) {
                return;
            }
            try {
                glVertexAttrib4f.invokeExact(index, x, y, z, w);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, prefix + ".glVertexAttrib4f", t);
            }
        }

        private int selectIndexedCapMode() {
            if (coreIsEnabledi == null && extIsEnabledi == null) {
                return IDX_MODE_NONE;
            }
            if (getCapabilities == null) {
                return coreIsEnabledi != null ? IDX_MODE_CORE : IDX_MODE_EXT;
            }
            try {
                Object caps = getCapabilities.invokeExact();
                if (caps == null) {
                    return IDX_MODE_NONE;
                }
                if (coreIsEnabledi != null && hasCoreIndexedCap != null
                        && (boolean) hasCoreIndexedCap.invokeExact(caps)) {
                    return IDX_MODE_CORE;
                }
                if (extIsEnabledi != null && hasExtIndexedCap != null
                        && (boolean) hasExtIndexedCap.invokeExact(caps)) {
                    return IDX_MODE_EXT;
                }
                return IDX_MODE_NONE;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return IDX_MODE_NONE;
            }
        }

        boolean supportsIndexedGlCaps() {
            return selectIndexedCapMode() != IDX_MODE_NONE;
        }

        boolean isGlCapEnabledIndexed(int cap, int index, HostDiagRing diag, String prefix) {
            int mode = selectIndexedCapMode();
            MethodHandle h = mode == IDX_MODE_CORE ? coreIsEnabledi
                    : (mode == IDX_MODE_EXT ? extIsEnabledi : null);
            if (h == null) {
                throw new UnsupportedOperationException(prefix + " indexed GL capability queries are unsupported");
            }
            try {
                return (boolean) h.invokeExact(cap, index);
            } catch (Throwable t) {
                String name = mode == IDX_MODE_CORE ? ".glIsEnabledi" : ".glIsEnabledIndexedEXT";
                throw wrapGlFailure(diag, prefix + name, t);
            }
        }

        void setGlCapEnabledIndexed(int cap, int index, boolean enabled, HostDiagRing diag, String prefix) {
            int mode = selectIndexedCapMode();
            MethodHandle h;
            if (mode == IDX_MODE_CORE) {
                h = enabled ? coreEnablei : coreDisablei;
            } else if (mode == IDX_MODE_EXT) {
                h = enabled ? extEnablei : extDisablei;
            } else {
                throw new UnsupportedOperationException(prefix + " indexed GL capability toggles are unsupported");
            }
            try {
                h.invokeExact(cap, index);
            } catch (Throwable t) {
                String name = mode == IDX_MODE_CORE
                        ? (enabled ? ".glEnablei" : ".glDisablei")
                        : (enabled ? ".glEnableIndexedEXT" : ".glDisableIndexedEXT");
                throw wrapGlFailure(diag, prefix + name, t);
            }
        }

        int getTexLevelParameteri(int target, int level, int pname, HostDiagRing diag, String prefix) {
            if (glGetTexLevelParameteri != null) {
                try {
                    return (int) glGetTexLevelParameteri.invokeExact(target, level, pname);
                } catch (Throwable t) {
                    throw wrapGlFailure(diag, prefix + ".glGetTexLevelParameteri", t);
                }
            }
            if (glGetTexLevelParameteriv != null) {
                try {
                    texLevelScratch[0] = 0;
                    glGetTexLevelParameteriv.invokeExact(target, level, pname, texLevelScratch);
                    return texLevelScratch[0];
                } catch (Throwable t) {
                    throw wrapGlFailure(diag, prefix + ".glGetTexLevelParameteriv", t);
                }
            }
            return 0;
        }
    }

    private static final String MC26_GL_STATE_MANAGER = "com.mojang.blaze3d.opengl.GlStateManager";
    private static final String MC26_RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem";
    private static final String MC26_GPU_DEVICE = "com.mojang.blaze3d.systems.GpuDevice";
    private static final String MC26_GPU_DEVICE_BACKEND = "com.mojang.blaze3d.systems.GpuDeviceBackend";
    private static final String MC26_GL_DEVICE = "com.mojang.blaze3d.opengl.GlDevice";
    private static final String MC26_GL_COMMAND_ENCODER = "com.mojang.blaze3d.opengl.GlCommandEncoder";

    /**
     * Optional cache-aware hook keeping Mojang's managed OpenGL state synchronized with bridge
     * transitions.
     *
     * <p>On Minecraft 26.1.2+, {@code com.mojang.blaze3d.opengl.GlStateManager._glBindFramebuffer}
     * caches static {@code readFbo} and {@code writeFbo}, and
     * {@code com.mojang.blaze3d.opengl.GlCommandEncoder} caches instance {@code lastProgram}.
     * Restoring framebuffers through raw LWJGL alone after
     * {@code GlCommandEncoder.finishRenderPass} binds {@code 0} leaves {@code readFbo}/{@code writeFbo}
     * at {@code 0}, causing a subsequent managed bind of {@code 0} to be skipped.
     *
     * <p>On Minecraft 1.21.1, read-only {@code javap} confirms that
     * {@code com.mojang.blaze3d.platform.GlStateManager._glBindFramebuffer} and
     * {@code _glUseProgram} forward straight to LWJGL 3 with no framebuffer or program cache, so
     * no managed sync hook is required for 1.21.1 or 1.7.10.
     *
     * <p>Every bridge call runs while {@link #isBypassActive()} is {@code true} so patched
     * {@code GlStateManager} methods never re-intercept internal binds or restores.
     */
    public interface ManagedGlStateSync {
        /** Binds {@code framebuffer} on {@code target} through the managed GL state cache. */
        void bindFramebuffer(int target, int framebuffer);

        /** Installs {@code program} through the managed GL wrapper ({@code 0} unbinds). */
        void useProgram(int program);

        /**
         * Invalidates any cached host shader program reference (such as Minecraft 26.1.2's
         * instance-level {@code GlCommandEncoder.lastProgram}) when a transition changes the active
         * program or returns from arbitrary host rendering. Default implementation is a no-op.
         */
        default void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
        }
    }

    /**
     * Invokes {@link ManagedGlStateSync#clearCachedProgramIfNeeded(int, int)} when
     * {@code sync != null} and {@code previousProgram != newProgram}.
     *
     * <p>Pass {@code previousProgram = -1} when returning from host rendering (for example
     * Minecraft 26.1.2's {@code ChunkSectionsToRender.renderGroup}) that may have updated
     * {@code GlCommandEncoder.lastProgram} without passing through this bridge.
     */
    public static void clearCachedProgramIfNeeded(
            ManagedGlStateSync sync, int previousProgram, int newProgram) {
        if (sync != null && previousProgram != newProgram) {
            sync.clearCachedProgramIfNeeded(previousProgram, newProgram);
        }
    }

    /**
     * Reflectively binds a {@link ManagedGlStateSync} targeting Minecraft 26.1.2's
     * {@code com.mojang.blaze3d.opengl.GlStateManager} (and optional
     * {@code GlCommandEncoder.lastProgram} invalidation). Returns {@code null} when
     * {@code mcVersion < HostAbi.MC_26_1_2} or when the class is absent on {@code loader}.
     */
    public static ManagedGlStateSync bindManagedGlStateSync(
            int mcVersion, ClassLoader loader, HostDiagRing diag) {
        if (mcVersion < HostAbi.MC_26_1_2) {
            return null;
        }
        ClassLoader cl = loader != null ? loader : ShaderGbufferBridge.class.getClassLoader();
        Class<?> gsm = loadClassOptional(MC26_GL_STATE_MANAGER, cl);
        if (gsm == null) {
            return null;
        }
        Class<?> renderSystem = loadClassOptional(MC26_RENDER_SYSTEM, cl);
        Class<?> gpuDevice = loadClassOptional(MC26_GPU_DEVICE, cl);
        Class<?> gpuDeviceBackend = loadClassOptional(MC26_GPU_DEVICE_BACKEND, cl);
        Class<?> glDevice = loadClassOptional(MC26_GL_DEVICE, cl);
        Class<?> glCommandEncoder = loadClassOptional(MC26_GL_COMMAND_ENCODER, cl);
        return ReflectiveMc26GlStateSync.bindFromClasses(
                gsm, renderSystem, gpuDevice, gpuDeviceBackend, glDevice, glCommandEncoder, diag);
    }

    static ManagedGlStateSync bindManagedGlStateSyncFromClasses(
            Class<?> glStateManagerClass,
            Class<?> renderSystemClass,
            Class<?> glDeviceClass,
            Class<?> glCommandEncoderClass,
            HostDiagRing diag) {
        return ReflectiveMc26GlStateSync.bindFromClasses(
                glStateManagerClass, renderSystemClass, null, null, glDeviceClass, glCommandEncoderClass, diag);
    }

    static ManagedGlStateSync bindManagedGlStateSyncFromClasses(
            Class<?> glStateManagerClass,
            Class<?> renderSystemClass,
            Class<?> gpuDeviceClass,
            Class<?> gpuDeviceBackendClass,
            Class<?> glDeviceClass,
            Class<?> glCommandEncoderClass,
            HostDiagRing diag) {
        return ReflectiveMc26GlStateSync.bindFromClasses(
                glStateManagerClass,
                renderSystemClass,
                gpuDeviceClass,
                gpuDeviceBackendClass,
                glDeviceClass,
                glCommandEncoderClass,
                diag);
    }

    private static final class ReflectiveMc26GlStateSync implements ManagedGlStateSync {
        private final MethodHandle bindFramebuffer;
        private final MethodHandle useProgram;
        private final MethodHandle getFramebuffer;
        private final MethodHandle tryGetDevice;
        private final MethodHandle getDeviceBackend;
        private final MethodHandle createCommandEncoder;
        private final MethodHandle clearLastProgram;
        private final Class<?> gpuDeviceClass;
        private final Class<?> glDeviceClass;
        private final Class<?> glCommandEncoderClass;
        private final HostDiagRing diag;
        private volatile boolean lastProgramClearFailed;

        private ReflectiveMc26GlStateSync(
                MethodHandle bindFramebuffer,
                MethodHandle useProgram,
                MethodHandle getFramebuffer,
                MethodHandle tryGetDevice,
                MethodHandle getDeviceBackend,
                MethodHandle createCommandEncoder,
                MethodHandle clearLastProgram,
                Class<?> gpuDeviceClass,
                Class<?> glDeviceClass,
                Class<?> glCommandEncoderClass,
                HostDiagRing diag) {
            this.bindFramebuffer = bindFramebuffer;
            this.useProgram = useProgram;
            this.getFramebuffer = getFramebuffer;
            this.tryGetDevice = tryGetDevice;
            this.getDeviceBackend = getDeviceBackend;
            this.createCommandEncoder = createCommandEncoder;
            this.clearLastProgram = clearLastProgram;
            this.gpuDeviceClass = gpuDeviceClass;
            this.glDeviceClass = glDeviceClass;
            this.glCommandEncoderClass = glCommandEncoderClass;
            this.diag = diag;
        }

        static ReflectiveMc26GlStateSync bindFromClasses(
                Class<?> gsm,
                Class<?> renderSystem,
                Class<?> gpuDevice,
                Class<?> gpuDeviceBackend,
                Class<?> glDevice,
                Class<?> glCommandEncoder,
                HostDiagRing diag) {
            if (gsm == null) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle bindFbo = findStaticOptional(
                    pub, gsm, "_glBindFramebuffer", MethodType.methodType(void.class, int.class, int.class));
            if (bindFbo == null) {
                return null;
            }
            MethodHandle useProg = findStaticOptional(
                    pub, gsm, "_glUseProgram", MethodType.methodType(void.class, int.class));
            MethodHandle getFbo = findStaticOptional(
                    pub, gsm, "getFrameBuffer", MethodType.methodType(int.class, int.class));
            MethodHandle tryGet = null;
            MethodHandle getBackend = null;
            MethodHandle createEnc = null;
            MethodHandle clearLp = null;
            Class<?> wrapperClass = null;
            if (renderSystem != null && glDevice != null && glCommandEncoder != null) {
                try {
                    MethodHandles.Lookup lookup = MethodHandles.lookup();
                    Method tryGetMethod = renderSystem.getMethod("tryGetDevice");
                    tryGetMethod.setAccessible(true);
                    tryGet = lookup.unreflect(tryGetMethod).asType(MethodType.methodType(Object.class));

                    Class<?> candidateWrapper = gpuDevice;
                    if (candidateWrapper == null) {
                        Class<?> retType = tryGetMethod.getReturnType();
                        if (retType != Object.class && !retType.isAssignableFrom(glDevice)) {
                            candidateWrapper = retType;
                        }
                    }
                    if (candidateWrapper != null
                            && !candidateWrapper.isInterface()
                            && !candidateWrapper.isAssignableFrom(glDevice)) {
                        Field backendField = candidateWrapper.getDeclaredField("backend");
                        backendField.setAccessible(true);
                        getBackend = lookup.unreflectGetter(backendField)
                                .asType(MethodType.methodType(Object.class, Object.class));
                        wrapperClass = candidateWrapper;
                        if (gpuDeviceBackend == null && backendField.getType() != Object.class) {
                            gpuDeviceBackend = backendField.getType();
                        }
                    }

                    // Prefer public GpuDeviceBackend.createCommandEncoder when GlDevice implements it,
                    // avoiding wrapper allocation on GpuDevice.createCommandEncoder(). Always use
                    // setAccessible(true) + MethodHandles.lookup().unreflect so package-private
                    // GlDevice/GlCommandEncoder members succeed on Java 8 through JDK 25+.
                    Class<?> encoderOwner = (gpuDeviceBackend != null && gpuDeviceBackend.isAssignableFrom(glDevice))
                            ? gpuDeviceBackend
                            : glDevice;
                    Method createEncMethod = encoderOwner.getMethod("createCommandEncoder");
                    createEncMethod.setAccessible(true);
                    createEnc = lookup.unreflect(createEncMethod)
                            .asType(MethodType.methodType(Object.class, Object.class));

                    Field lpField = glCommandEncoder.getDeclaredField("lastProgram");
                    lpField.setAccessible(true);
                    clearLp = lookup.unreflectSetter(lpField)
                            .asType(MethodType.methodType(void.class, Object.class, Object.class));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    tryGet = null;
                    getBackend = null;
                    createEnc = null;
                    clearLp = null;
                    wrapperClass = null;
                    logInfo(diag, "GBUFFER_MC26_ENCODER_SYNC_SKIPPED",
                            "Optional GlCommandEncoder.lastProgram reset unavailable: " + e);
                }
            }
            return new ReflectiveMc26GlStateSync(
                    bindFbo,
                    useProg,
                    getFbo,
                    tryGet,
                    getBackend,
                    createEnc,
                    clearLp,
                    wrapperClass,
                    glDevice,
                    glCommandEncoder,
                    diag);
        }

        boolean hasUseProgram() {
            return useProgram != null;
        }

        MethodHandle getFramebufferHandle() {
            return getFramebuffer;
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            try {
                bindFramebuffer.invokeExact(target, framebuffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "MC26.GlStateManager._glBindFramebuffer", t);
            }
        }

        @Override
        public void useProgram(int program) {
            if (useProgram == null) {
                return;
            }
            try {
                useProgram.invokeExact(program);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "MC26.GlStateManager._glUseProgram", t);
            }
        }

        @Override
        public void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
            if (previousProgram == newProgram || clearLastProgram == null || lastProgramClearFailed) {
                return;
            }
            try {
                Object device = tryGetDevice.invokeExact();
                if (device == null) {
                    return;
                }
                if (getDeviceBackend != null && gpuDeviceClass != null && gpuDeviceClass.isInstance(device)) {
                    device = getDeviceBackend.invokeExact(device);
                    if (device == null) {
                        return;
                    }
                }
                if (!glDeviceClass.isInstance(device)) {
                    return;
                }
                Object encoder = createCommandEncoder.invokeExact(device);
                if (encoder == null || !glCommandEncoderClass.isInstance(encoder)) {
                    return;
                }
                clearLastProgram.invokeExact(encoder, (Object) null);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                lastProgramClearFailed = true;
                logWarn(diag, "GBUFFER_MC26_CLEAR_PROGRAM_FAILED",
                        "Failed clearing GlCommandEncoder.lastProgram; disabling cache reset: " + t);
            }
        }
    }

    /**
     * Reflective LWJGL 3 OpenGL callback implementation (Minecraft 1.21.1 and
     * 26.1.2) resolved once via {@link MethodHandle} with zero compile-time
     * dependency on {@code org.lwjgl.*}. When Minecraft 26.1.2's
     * {@code com.mojang.blaze3d.opengl.GlStateManager} is present on the target
     * {@link ClassLoader}, framebuffer and program binds route through
     * {@link ManagedGlStateSync} so Mojang's cached {@code readFbo}/{@code writeFbo}
     * stay synchronized.
     */
    public static final class Lwjgl3GlCallbacks implements GlCallbacks {
        private static final int[] NONE_BUFFER = new int[] { GL_NONE };
        static volatile Lwjgl3GlCallbacks lastBound;
        private static final ThreadLocal<ByteBuffer> BOOL4_SCRATCH = new ThreadLocal<ByteBuffer>() {
            @Override
            protected ByteBuffer initialValue() {
                return ByteBuffer.allocateDirect(4);
            }
        };

        private final MethodHandle glBindFramebuffer;
        private final MethodHandle glBlitFramebuffer;
        private final MethodHandle glDrawBuffers;
        private final MethodHandle glUseProgram;
        private final MethodHandle glViewport;
        private final MethodHandle glActiveTexture;
        private final MethodHandle glBindTexture;
        private final MethodHandle glGetInteger;
        private final MethodHandle glGetIntegerv;
        private final MethodHandle glGenFramebuffers;
        private final MethodHandle glDeleteFramebuffers;
        private final MethodHandle glFramebufferTexture2D;
        private final MethodHandle glGetUniformLocation;
        private final MethodHandle glUniformMatrix4fv;
        private final MethodHandle glUniform1i;
        private final MethodHandle glUniform1f;
        private final MethodHandle glUniform3f;
        private final MethodHandle glUniform4f;
        private final MethodHandle glUniformMatrix3fv;
        private final MethodHandle glClearColor;
        private final MethodHandle glClearDepth;
        private final MethodHandle glClear;
        private final MethodHandle glColorMask;
        private final MethodHandle glDepthMask;
        private final MethodHandle glEnable;
        private final MethodHandle glDisable;
        private final MethodHandle glIsEnabled;
        private final MethodHandle glGetBoolean;
        private final MethodHandle glGetBooleanv;
        private final MethodHandle glGetFloatv;
        private final MethodHandle glGetDouble;
        private final MethodHandle glGetFboAttachParam;
        private final ManagedGlStateSync managedSync;
        private final MethodHandle managedGetFramebuffer;
        private final boolean managedHasUseProgram;
        private final AuxGlHandles aux;
        private final HostDiagRing diag;

        private Lwjgl3GlCallbacks(
                MethodHandle glBindFramebuffer,
                MethodHandle glBlitFramebuffer,
                MethodHandle glDrawBuffers,
                MethodHandle glUseProgram,
                MethodHandle glViewport,
                MethodHandle glActiveTexture,
                MethodHandle glBindTexture,
                MethodHandle glGetInteger,
                MethodHandle glGetIntegerv,
                MethodHandle glGenFramebuffers,
                MethodHandle glDeleteFramebuffers,
                MethodHandle glFramebufferTexture2D,
                MethodHandle glGetUniformLocation,
                MethodHandle glUniformMatrix4fv,
                MethodHandle glUniform1i,
                MethodHandle glUniform1f,
                MethodHandle glUniform3f,
                MethodHandle glUniform4f,
                MethodHandle glUniformMatrix3fv,
                MethodHandle glClearColor,
                MethodHandle glClearDepth,
                MethodHandle glClear,
                MethodHandle glColorMask,
                MethodHandle glDepthMask,
                MethodHandle glEnable,
                MethodHandle glDisable,
                MethodHandle glIsEnabled,
                MethodHandle glGetBoolean,
                MethodHandle glGetBooleanv,
                MethodHandle glGetFloatv,
                MethodHandle glGetDouble,
                MethodHandle glGetFboAttachParam,
                ManagedGlStateSync managedSync,
                MethodHandle managedGetFramebuffer,
                boolean managedHasUseProgram,
                AuxGlHandles aux,
                HostDiagRing diag) {
            this.glBindFramebuffer = glBindFramebuffer;
            this.glBlitFramebuffer = glBlitFramebuffer;
            this.glDrawBuffers = glDrawBuffers;
            this.glUseProgram = glUseProgram;
            this.glViewport = glViewport;
            this.glActiveTexture = glActiveTexture;
            this.glBindTexture = glBindTexture;
            this.glGetInteger = glGetInteger;
            this.glGetIntegerv = glGetIntegerv;
            this.glGenFramebuffers = glGenFramebuffers;
            this.glDeleteFramebuffers = glDeleteFramebuffers;
            this.glFramebufferTexture2D = glFramebufferTexture2D;
            this.glGetUniformLocation = glGetUniformLocation;
            this.glUniformMatrix4fv = glUniformMatrix4fv;
            this.glUniform1i = glUniform1i;
            this.glUniform1f = glUniform1f;
            this.glUniform3f = glUniform3f;
            this.glUniform4f = glUniform4f;
            this.glUniformMatrix3fv = glUniformMatrix3fv;
            this.glClearColor = glClearColor;
            this.glClearDepth = glClearDepth;
            this.glClear = glClear;
            this.glColorMask = glColorMask;
            this.glDepthMask = glDepthMask;
            this.glEnable = glEnable;
            this.glDisable = glDisable;
            this.glIsEnabled = glIsEnabled;
            this.glGetBoolean = glGetBoolean;
            this.glGetBooleanv = glGetBooleanv;
            this.glGetFloatv = glGetFloatv;
            this.glGetDouble = glGetDouble;
            this.glGetFboAttachParam = glGetFboAttachParam;
            this.managedSync = managedSync;
            this.managedGetFramebuffer = managedGetFramebuffer;
            this.managedHasUseProgram = managedHasUseProgram;
            this.aux = aux;
            this.diag = diag;
        }

        /** Binds LWJGL 3 OpenGL entry points from {@code loader}, or returns {@code null} if absent. */
        public static Lwjgl3GlCallbacks bind(ClassLoader loader) {
            return bind(loader, null);
        }

        /**
         * Binds LWJGL 3 OpenGL entry points from {@code loader}, attaching optional Minecraft
         * 26.1.2 {@link ManagedGlStateSync} when {@code com.mojang.blaze3d.opengl.GlStateManager}
         * is present.
         */
        public static Lwjgl3GlCallbacks bind(ClassLoader loader, HostDiagRing diag) {
            return bind(HostAbi.MC_26_1_2, loader, diag);
        }

        /**
         * Binds LWJGL 3 OpenGL entry points from {@code loader}, attaching optional
         * {@link ManagedGlStateSync} only when {@code mcVersion >= HostAbi.MC_26_1_2}.
         */
        public static Lwjgl3GlCallbacks bind(int mcVersion, ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : ShaderGbufferBridge.class.getClassLoader();
            try {
                Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, cl);
                Class<?> gl13 = Class.forName("org.lwjgl.opengl.GL13", false, cl);
                Class<?> gl15 = loadClassOptional("org.lwjgl.opengl.GL15", cl);
                Class<?> gl20 = Class.forName("org.lwjgl.opengl.GL20", false, cl);
                Class<?> gl30 = Class.forName("org.lwjgl.opengl.GL30", false, cl);
                Class<?> glClass = loadClassOptional("org.lwjgl.opengl.GL", cl);
                ManagedGlStateSync sync = bindManagedGlStateSync(mcVersion, cl, diag);
                Lwjgl3GlCallbacks bound = bindFromClasses(gl11, gl13, gl15, gl20, gl30, glClass, sync, diag);
                if (bound != null) {
                    lastBound = bound;
                }
                return bound;
            } catch (ClassNotFoundException | LinkageError e) {
                logInfo(diag, "GBUFFER_LWJGL3_UNAVAILABLE", "LWJGL 3 OpenGL classes unavailable: " + e);
                return null;
            }
        }

        static Lwjgl3GlCallbacks bindFromClasses(
                Class<?> gl11, Class<?> gl13, Class<?> gl20, Class<?> gl30, HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, null, gl20, gl30, null, diag);
        }

        static Lwjgl3GlCallbacks bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                ManagedGlStateSync managedSync,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, null, gl20, gl30, managedSync, diag);
        }

        static Lwjgl3GlCallbacks bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl15,
                Class<?> gl20,
                Class<?> gl30,
                ManagedGlStateSync managedSync,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, gl15, gl20, gl30, null, managedSync, diag);
        }

        static Lwjgl3GlCallbacks bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl15,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> glCapsOwner,
                ManagedGlStateSync managedSync,
                HostDiagRing diag) {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            try {
                MethodHandle bindFbo = pub.findStatic(
                        gl30, "glBindFramebuffer", MethodType.methodType(void.class, int.class, int.class));
                MethodHandle blitFbo = pub.findStatic(
                        gl30,
                        "glBlitFramebuffer",
                        MethodType.methodType(
                                void.class,
                                int.class, int.class, int.class, int.class,
                                int.class, int.class, int.class, int.class,
                                int.class, int.class));
                MethodHandle drawBufs = pub.findStatic(
                        gl20, "glDrawBuffers", MethodType.methodType(void.class, int[].class));
                MethodHandle useProg = pub.findStatic(
                        gl20, "glUseProgram", MethodType.methodType(void.class, int.class));
                MethodHandle viewport = pub.findStatic(
                        gl11,
                        "glViewport",
                        MethodType.methodType(void.class, int.class, int.class, int.class, int.class));
                MethodHandle activeTex = pub.findStatic(
                        gl13, "glActiveTexture", MethodType.methodType(void.class, int.class));
                MethodHandle bindTex = pub.findStatic(
                        gl11, "glBindTexture", MethodType.methodType(void.class, int.class, int.class));
                MethodHandle getInt = pub.findStatic(
                        gl11, "glGetInteger", MethodType.methodType(int.class, int.class));
                MethodHandle getIntv = pub.findStatic(
                        gl11, "glGetIntegerv", MethodType.methodType(void.class, int.class, int[].class));
                MethodHandle genFbo = findStaticOptional(
                        pub, gl30, "glGenFramebuffers", MethodType.methodType(int.class));
                MethodHandle delFbo = findStaticOptional(
                        pub, gl30, "glDeleteFramebuffers", MethodType.methodType(void.class, int.class));
                MethodHandle fboTex2D = findStaticOptional(
                        pub, gl30, "glFramebufferTexture2D",
                        MethodType.methodType(void.class, int.class, int.class, int.class, int.class, int.class));
                MethodHandle getUniLoc = findStaticOptional(
                        pub, gl20, "glGetUniformLocation",
                        MethodType.methodType(int.class, int.class, CharSequence.class));
                MethodHandle uniMat4 = findStaticOptional(
                        pub, gl20, "glUniformMatrix4fv",
                        MethodType.methodType(void.class, int.class, boolean.class, float[].class));
                MethodHandle uni1i = findStaticOptional(
                        pub, gl20, "glUniform1i",
                        MethodType.methodType(void.class, int.class, int.class));
                MethodHandle uni1f = findStaticOptional(
                        pub, gl20, "glUniform1f",
                        MethodType.methodType(void.class, int.class, float.class));
                MethodHandle uni3f = findStaticOptional(
                        pub, gl20, "glUniform3f",
                        MethodType.methodType(void.class, int.class, float.class, float.class, float.class));
                MethodHandle uni4f = findStaticOptional(
                        pub, gl20, "glUniform4f",
                        MethodType.methodType(void.class, int.class, float.class, float.class, float.class, float.class));
                MethodHandle uniMat3 = findStaticOptional(
                        pub, gl20, "glUniformMatrix3fv",
                        MethodType.methodType(void.class, int.class, boolean.class, float[].class));
                MethodHandle clearCol = findStaticOptional(
                        pub, gl11, "glClearColor",
                        MethodType.methodType(void.class, float.class, float.class, float.class, float.class));
                MethodHandle clearDep = findStaticOptional(
                        pub, gl11, "glClearDepth",
                        MethodType.methodType(void.class, double.class));
                MethodHandle clearBuf = findStaticOptional(
                        pub, gl11, "glClear",
                        MethodType.methodType(void.class, int.class));
                MethodHandle colMask = findStaticOptional(
                        pub, gl11, "glColorMask",
                        MethodType.methodType(void.class, boolean.class, boolean.class, boolean.class, boolean.class));
                MethodHandle depMask = findStaticOptional(
                        pub, gl11, "glDepthMask",
                        MethodType.methodType(void.class, boolean.class));
                MethodHandle enableCap = findStaticOptional(
                        pub, gl11, "glEnable",
                        MethodType.methodType(void.class, int.class));
                MethodHandle disableCap = findStaticOptional(
                        pub, gl11, "glDisable",
                        MethodType.methodType(void.class, int.class));
                MethodHandle isEnabledCap = findStaticOptional(
                        pub, gl11, "glIsEnabled",
                        MethodType.methodType(boolean.class, int.class));
                MethodHandle getBool = findStaticOptional(
                        pub, gl11, "glGetBoolean",
                        MethodType.methodType(boolean.class, int.class));
                MethodHandle getBoolv = findStaticOptional(
                        pub, gl11, "glGetBooleanv",
                        MethodType.methodType(void.class, int.class, ByteBuffer.class));
                MethodHandle getFloatv = findStaticOptional(
                        pub, gl11, "glGetFloatv",
                        MethodType.methodType(void.class, int.class, float[].class));
                MethodHandle getDouble = findStaticOptional(
                        pub, gl11, "glGetDouble",
                        MethodType.methodType(double.class, int.class));
                MethodHandle getFboAttach = findStaticOptional(
                        pub, gl30, "glGetFramebufferAttachmentParameteri",
                        MethodType.methodType(int.class, int.class, int.class, int.class));
                MethodHandle managedGetFbo = null;
                boolean managedUseProg = false;
                if (managedSync instanceof ReflectiveMc26GlStateSync) {
                    ReflectiveMc26GlStateSync mc26 = (ReflectiveMc26GlStateSync) managedSync;
                    managedGetFbo = mc26.getFramebufferHandle();
                    managedUseProg = mc26.hasUseProgram();
                } else if (managedSync != null) {
                    managedUseProg = true;
                }
                AuxGlHandles aux = AuxGlHandles.bind(
                        pub, gl11, gl15, gl20, gl30, null, glCapsOwner, "OpenGL30", null, true);
                return new Lwjgl3GlCallbacks(
                        bindFbo, blitFbo, drawBufs, useProg, viewport, activeTex, bindTex, getInt, getIntv,
                        genFbo, delFbo, fboTex2D,
                        getUniLoc, uniMat4, uni1i, uni1f, uni3f, uni4f,
                        uniMat3, clearCol, clearDep, clearBuf, colMask, depMask,
                        enableCap, disableCap, isEnabledCap, getBool, getBoolv, getFloatv, getDouble, getFboAttach,
                        managedSync, managedGetFbo, managedUseProg, aux, diag);
            } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
                logInfo(diag, "GBUFFER_LWJGL3_BIND_FAILED", "LWJGL 3 OpenGL method binding failed: " + e);
                return null;
            }
        }

        /** Returns the attached {@link ManagedGlStateSync} hook, or {@code null} when direct LWJGL is used. */
        public ManagedGlStateSync managedGlStateSync() {
            return managedSync;
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            try {
                if (managedSync != null) {
                    boolean isRead = (target == GL_READ_FRAMEBUFFER || target == GL_FRAMEBUFFER);
                    boolean isDraw = (target == GL_DRAW_FRAMEBUFFER || target == GL_FRAMEBUFFER);
                    boolean needRawRead = false;
                    boolean needRawDraw = false;
                    if (managedGetFramebuffer != null) {
                        if (isRead) {
                            needRawRead = ((int) managedGetFramebuffer.invokeExact(GL_READ_FRAMEBUFFER) == framebuffer);
                        }
                        if (isDraw) {
                            needRawDraw = ((int) managedGetFramebuffer.invokeExact(GL_DRAW_FRAMEBUFFER) == framebuffer);
                        }
                    } else {
                        needRawRead = isRead;
                        needRawDraw = isDraw;
                    }
                    managedSync.bindFramebuffer(target, framebuffer);
                    if (needRawRead && needRawDraw && target == GL_FRAMEBUFFER) {
                        glBindFramebuffer.invokeExact(GL_FRAMEBUFFER, framebuffer);
                    } else {
                        if (needRawRead) {
                            glBindFramebuffer.invokeExact(GL_READ_FRAMEBUFFER, framebuffer);
                        }
                        if (needRawDraw) {
                            glBindFramebuffer.invokeExact(GL_DRAW_FRAMEBUFFER, framebuffer);
                        }
                    }
                    BridgeHook.recordGlBindFramebuffer(target, framebuffer);
                    return;
                }
                glBindFramebuffer.invokeExact(target, framebuffer);
                BridgeHook.recordGlBindFramebuffer(target, framebuffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glBindFramebuffer", t);
            }
        }

        @Override
        public void drawBuffers(int[] buffers) {
            int[] arg = (buffers == null || buffers.length == 0) ? NONE_BUFFER : buffers;
            if (arg.length > MAX_DRAW_BUFFERS) {
                throw new IllegalArgumentException("Too many draw buffers: " + arg.length);
            }
            try {
                glDrawBuffers.invokeExact(arg);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDrawBuffers", t);
            }
        }

        @Override
        public void useProgram(int program) {
            try {
                if (managedSync != null) {
                    if (managedHasUseProgram) {
                        managedSync.useProgram(program);
                    } else {
                        glUseProgram.invokeExact(program);
                    }
                    managedSync.clearCachedProgramIfNeeded(-1, program);
                    BridgeHook.recordGlUseProgram(program);
                    return;
                }
                glUseProgram.invokeExact(program);
                BridgeHook.recordGlUseProgram(program);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUseProgram", t);
            }
        }

        @Override
        public void viewport(int x, int y, int width, int height) {
            try {
                glViewport.invokeExact(x, y, width, height);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glViewport", t);
            }
        }

        @Override
        public void activeTexture(int textureUnit) {
            try {
                glActiveTexture.invokeExact(textureUnit);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glActiveTexture", t);
            }
        }

        @Override
        public void bindTexture2D(int texture) {
            try {
                glBindTexture.invokeExact(GL_TEXTURE_2D, texture);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glBindTexture", t);
            }
        }

        @Override
        public void blitDepth(int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight) {
            boolean useHint = hasBlitRestoreHint();
            int prevRead = useHint ? blitRestoreHintRead : getInteger(GL_READ_FRAMEBUFFER_BINDING);
            int prevDraw = useHint ? blitRestoreHintDraw : getInteger(GL_FRAMEBUFFER_BINDING);
            try {
                bindFramebuffer(GL_READ_FRAMEBUFFER, srcFbo);
                bindFramebuffer(GL_DRAW_FRAMEBUFFER, dstFbo);
                glBlitFramebuffer.invokeExact(
                        0, 0, srcWidth, srcHeight,
                        0, 0, dstWidth, dstHeight,
                        GL_DEPTH_BUFFER_BIT, GL_NEAREST);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glBlitFramebuffer", t);
            } finally {
                restoreReadDrawFbos(this, prevRead, prevDraw, diag);
            }
        }

        @Override
        public int getBoundFramebuffer() {
            return getInteger(GL_FRAMEBUFFER_BINDING);
        }

        @Override
        public int getBoundReadFramebuffer() {
            return getInteger(GL_READ_FRAMEBUFFER_BINDING);
        }

        @Override
        public int genFramebuffer() {
            if (glGenFramebuffers == null || glDeleteFramebuffers == null || glFramebufferTexture2D == null) {
                return 0;
            }
            try {
                return (int) glGenFramebuffers.invokeExact();
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGenFramebuffers", t);
            }
        }

        @Override
        public void deleteFramebuffer(int framebuffer) {
            if (glDeleteFramebuffers == null || framebuffer <= 0) {
                return;
            }
            try {
                glDeleteFramebuffers.invokeExact(framebuffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDeleteFramebuffers", t);
            }
        }

        @Override
        public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            if (glFramebufferTexture2D == null) {
                return;
            }
            try {
                glFramebufferTexture2D.invokeExact(target, attachment, textarget, texture, level);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glFramebufferTexture2D", t);
            }
        }

        @Override
        public int getBoundProgram() {
            return getInteger(GL_CURRENT_PROGRAM);
        }

        @Override
        public boolean getViewport(int[] out4) {
            if (out4 == null || out4.length < 4) {
                throw new IllegalArgumentException("out4 must have length >= 4");
            }
            try {
                glGetIntegerv.invokeExact(GL_VIEWPORT, out4);
                return true;
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetIntegerv", t);
            }
        }

        @Override
        public int getUniformLocation(int program, String name) {
            if (glGetUniformLocation == null || program <= 0 || name == null) {
                return -1;
            }
            try {
                return (int) glGetUniformLocation.invokeExact(program, (CharSequence) name);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetUniformLocation", t);
            }
        }

        @Override
        public void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
            if (glUniformMatrix4fv == null || location < 0 || count <= 0 || matrices == null) {
                return;
            }
            if (count > Integer.MAX_VALUE / 16) {
                throw new IllegalArgumentException("Matrix count overflow: " + count);
            }
            int needed = count * 16;
            if (matrices.length < needed) {
                throw new IllegalArgumentException(
                        "matrices length " + matrices.length + " < count * 16 (" + needed + ")");
            }
            float[] arg = matrices.length == needed ? matrices : Arrays.copyOf(matrices, needed);
            try {
                glUniformMatrix4fv.invokeExact(location, transpose, arg);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniformMatrix4fv", t);
            }
        }

        @Override
        public void uniform1i(int location, int value) {
            if (glUniform1i == null || location < 0) {
                return;
            }
            try {
                glUniform1i.invokeExact(location, value);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniform1i", t);
            }
        }

        @Override
        public void uniform2i(int location, int v0, int v1) {
            aux.uniform2i(location, v0, v1, diag, "LWJGL3");
        }

        @Override
        public void uniform1f(int location, float value) {
            if (glUniform1f == null || location < 0) {
                return;
            }
            try {
                glUniform1f.invokeExact(location, value);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniform1f", t);
            }
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
            if (glUniform3f == null || location < 0) {
                return;
            }
            try {
                glUniform3f.invokeExact(location, x, y, z);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniform3f", t);
            }
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
            if (glUniform4f == null || location < 0) {
                return;
            }
            try {
                glUniform4f.invokeExact(location, x, y, z, w);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniform4f", t);
            }
        }

        @Override
        public void uniformMatrix3fv(int location, boolean transpose, float[] mat9) {
            if (glUniformMatrix3fv == null || location < 0 || mat9 == null) {
                return;
            }
            if (mat9.length < 9) {
                throw new IllegalArgumentException("mat9 length " + mat9.length + " < 9");
            }
            float[] arg = mat9.length == 9 ? mat9 : Arrays.copyOf(mat9, 9);
            try {
                glUniformMatrix3fv.invokeExact(location, transpose, arg);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glUniformMatrix3fv", t);
            }
        }

        @Override
        public boolean hasExtendedGlOps() {
            return glClear != null;
        }

        @Override
        public void clearColor(float r, float g, float b, float a) {
            if (glClearColor == null) {
                return;
            }
            try {
                glClearColor.invokeExact(r, g, b, a);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glClearColor", t);
            }
        }

        @Override
        public void clearDepth(double depth) {
            if (glClearDepth == null) {
                return;
            }
            try {
                glClearDepth.invokeExact(depth);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glClearDepth", t);
            }
        }

        @Override
        public void clear(int mask) {
            if (glClear == null) {
                return;
            }
            try {
                glClear.invokeExact(mask);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glClear", t);
            }
        }

        @Override
        public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            if (glColorMask == null) {
                return;
            }
            try {
                glColorMask.invokeExact(r, g, b, a);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glColorMask", t);
            }
        }

        @Override
        public void depthMask(boolean flag) {
            if (glDepthMask == null) {
                return;
            }
            try {
                glDepthMask.invokeExact(flag);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDepthMask", t);
            }
        }

        @Override
        public void setGlCapEnabled(int cap, boolean enabled) {
            MethodHandle mh = enabled ? glEnable : glDisable;
            if (mh == null) {
                return;
            }
            try {
                mh.invokeExact(cap);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, enabled ? "LWJGL3.glEnable" : "LWJGL3.glDisable", t);
            }
        }

        @Override
        public boolean isGlCapEnabled(int cap) {
            if (glIsEnabled == null) {
                return false;
            }
            try {
                return (boolean) glIsEnabled.invokeExact(cap);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glIsEnabled", t);
            }
        }

        @Override
        public boolean supportsIndexedGlCaps() {
            return aux.supportsIndexedGlCaps();
        }

        @Override
        public boolean isGlCapEnabledIndexed(int cap, int index) {
            return aux.isGlCapEnabledIndexed(cap, index, diag, "LWJGL3");
        }

        @Override
        public void setGlCapEnabledIndexed(int cap, int index, boolean enabled) {
            aux.setGlCapEnabledIndexed(cap, index, enabled, diag, "LWJGL3");
        }

        @Override
        public void getColorWriteMask(boolean[] out4) {
            if (glGetBooleanv == null || out4 == null || out4.length < 4) {
                return;
            }
            ByteBuffer buf = BOOL4_SCRATCH.get();
            buf.clear();
            try {
                glGetBooleanv.invokeExact(GL_COLOR_WRITEMASK, buf);
                out4[0] = buf.get(0) != 0;
                out4[1] = buf.get(1) != 0;
                out4[2] = buf.get(2) != 0;
                out4[3] = buf.get(3) != 0;
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetBooleanv", t);
            }
        }

        @Override
        public boolean getDepthWriteMask() {
            if (glGetBoolean == null) {
                return true;
            }
            try {
                return (boolean) glGetBoolean.invokeExact(GL_DEPTH_WRITEMASK);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetBoolean", t);
            }
        }

        @Override
        public void getClearColor(float[] out4) {
            if (glGetFloatv == null || out4 == null || out4.length < 4) {
                return;
            }
            try {
                glGetFloatv.invokeExact(GL_COLOR_CLEAR_VALUE, out4);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetFloatv", t);
            }
        }

        @Override
        public double getClearDepth() {
            if (glGetDouble == null) {
                return 1.0d;
            }
            try {
                return (double) glGetDouble.invokeExact(GL_DEPTH_CLEAR_VALUE);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetDouble", t);
            }
        }

        @Override
        public int getGlInteger(int pname) {
            return getInteger(pname);
        }

        @Override
        public int getFramebufferAttachmentObjectType(int target, int attachment) {
            if (glGetFboAttachParam == null) {
                return -1;
            }
            try {
                return (int) glGetFboAttachParam.invokeExact(
                        target, attachment, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetFramebufferAttachmentParameteri", t);
            }
        }

        @Override
        public int genTexture() {
            return aux.genTexture(diag, "LWJGL3");
        }

        @Override
        public void deleteTexture(int texture) {
            aux.deleteTexture(texture, diag, "LWJGL3");
        }

        @Override
        public void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels) {
            aux.texImage2D(target, level, internalFormat, width, height, format, type, pixels, diag, "LWJGL3");
        }

        @Override
        public void texParameteri(int target, int pname, int param) {
            aux.texParameteri(target, pname, param, diag, "LWJGL3");
        }

        @Override
        public void pixelStorei(int pname, int param) {
            aux.pixelStorei(pname, param, diag, "LWJGL3");
        }

        @Override
        public int getTexLevelParameteri(int target, int level, int pname) {
            return aux.getTexLevelParameteri(target, level, pname, diag, "LWJGL3");
        }

        @Override
        public int genVertexArray() {
            if (!aux.hasMeshOps || glDepthMask == null || glGetBoolean == null) {
                return 0;
            }
            try {
                return (int) aux.glGenVertexArrays.invokeExact();
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGenVertexArrays", t);
            }
        }

        @Override
        public void deleteVertexArray(int vao) {
            if (aux.glDeleteVertexArrays == null || vao <= 0) {
                return;
            }
            try {
                aux.glDeleteVertexArrays.invokeExact(vao);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDeleteVertexArrays", t);
            }
        }

        @Override
        public void bindVertexArray(int vao) {
            if (aux.glBindVertexArray == null) {
                return;
            }
            try {
                aux.glBindVertexArray.invokeExact(vao);
                BridgeHook.recordGlBindVertexArray(vao);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glBindVertexArray", t);
            }
        }

        @Override
        public int genBuffer() {
            if (aux.glGenBuffers == null || aux.glDeleteBuffers == null) {
                return 0;
            }
            try {
                return (int) aux.glGenBuffers.invokeExact();
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGenBuffers", t);
            }
        }

        @Override
        public void deleteBuffer(int buffer) {
            if (aux.glDeleteBuffers == null || buffer <= 0) {
                return;
            }
            try {
                aux.glDeleteBuffers.invokeExact(buffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDeleteBuffers", t);
            }
        }

        @Override
        public void bindBuffer(int target, int buffer) {
            aux.bindBuffer(target, buffer, diag, "LWJGL3");
        }

        @Override
        public void bufferData(int target, ByteBuffer data, int usage) {
            if (aux.glBufferData == null) {
                return;
            }
            try {
                aux.glBufferData.invokeExact(target, data, usage);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glBufferData", t);
            }
        }

        @Override
        public void enableVertexAttribArray(int index) {
            if (aux.glEnableVertexAttribArray == null) {
                return;
            }
            try {
                aux.glEnableVertexAttribArray.invokeExact(index);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glEnableVertexAttribArray", t);
            }
        }

        @Override
        public void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset) {
            if (aux.glVertexAttribPointer == null) {
                return;
            }
            try {
                aux.glVertexAttribPointer.invokeExact(index, size, type, normalized, stride, pointerOffset);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glVertexAttribPointer", t);
            }
        }

        @Override
        public void vertexAttrib4f(int index, float x, float y, float z, float w) {
            aux.vertexAttrib4f(index, x, y, z, w, diag, "LWJGL3");
        }

        @Override
        public void drawArrays(int mode, int first, int count) {
            if (aux.glDrawArrays == null) {
                return;
            }
            try {
                aux.glDrawArrays.invokeExact(mode, first, count);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glDrawArrays", t);
            }
        }

        private int getInteger(int pname) {
            try {
                return (int) glGetInteger.invokeExact(pname);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetInteger", t);
            }
        }
    }

    /**
     * Isolated nested adapter referencing {@code com.marrow.bridge.MarrowBridge} so
     * {@link ShaderGbufferBridge} can load without linking the bootstrap bridge until enabled.
     */
    private static final class BridgeHook implements com.marrow.bridge.MarrowBridge.GbufferListener {
        private final ShaderGbufferBridge owner;

        BridgeHook(ShaderGbufferBridge owner) {
            this.owner = owner;
        }

        static void recordGlUseProgram(int program) {
            try {
                com.marrow.bridge.MarrowBridge.recordGlUseProgram(program);
            } catch (NoClassDefFoundError ignored) {
            }
        }

        static void recordGlBindFramebuffer(int target, int framebuffer) {
            try {
                com.marrow.bridge.MarrowBridge.recordGlBindFramebuffer(target, framebuffer);
            } catch (NoClassDefFoundError ignored) {
            }
        }

        static void recordGlBindVertexArray(int vao) {
            try {
                com.marrow.bridge.MarrowBridge.onGlBindVertexArray(vao);
            } catch (NoClassDefFoundError ignored) {
            }
        }

        static boolean isDrawScopedSwapEnabled() {
            return com.marrow.bridge.MarrowBridge.gbufferDrawScopedSwap;
        }

        static void setDrawSwapped(boolean swapped) {
            com.marrow.bridge.MarrowBridge.setGbufferDrawSwapped(swapped);
        }

        static void setRenderLevelLockState(ShaderGbufferBridge owner, boolean pending, boolean locked) {
            BridgeHook hook = owner.bridgeHook;
            if (hook != null) {
                com.marrow.bridge.MarrowBridge.setGbufferRenderLevelState(hook, pending, locked);
            } else if (com.marrow.bridge.MarrowBridge.gbufferListener != null
                    || com.marrow.bridge.MarrowBridge.gbufferDrawListener != null
                    || (!pending && !locked && (com.marrow.bridge.MarrowBridge.gbufferFboLockActive
                            || com.marrow.bridge.MarrowBridge.isGbufferRenderLevelPending()))) {
                com.marrow.bridge.MarrowBridge.setGbufferRenderLevelState(null, pending, locked);
            }
        }

        static void attachAndSetRenderLevelPending(ShaderGbufferBridge owner) {
            if (com.marrow.bridge.MarrowBridge.gbufferListener != null) {
                BridgeHook hook = owner.bridgeHook;
                if (hook == null) {
                    hook = new BridgeHook(owner);
                    owner.bridgeHook = hook;
                }
                com.marrow.bridge.MarrowBridge.attachAndMarkGbufferRenderLevelPending(hook);
            }
        }

        static ByteBuffer frameView() {
            return com.marrow.bridge.MarrowBridge.frameView;
        }

        static void attachIfListenerPresent(ShaderGbufferBridge owner) {
            if (com.marrow.bridge.MarrowBridge.gbufferListener != null) {
                BridgeHook hook = owner.bridgeHook;
                if (hook == null) {
                    hook = new BridgeHook(owner);
                    owner.bridgeHook = hook;
                }
                if (com.marrow.bridge.MarrowBridge.gbufferDrawListener != hook) {
                    com.marrow.bridge.MarrowBridge.attachGbufferDrawListenerIfUnreplaced(hook, false);
                }
            }
        }

        static void reattachIfListenerPresent(ShaderGbufferBridge owner) {
            if (com.marrow.bridge.MarrowBridge.gbufferListener != null) {
                BridgeHook hook = owner.bridgeHook;
                if (hook == null) {
                    hook = new BridgeHook(owner);
                    owner.bridgeHook = hook;
                }
                if (com.marrow.bridge.MarrowBridge.gbufferDrawListener != hook
                        || com.marrow.bridge.MarrowBridge.isGbufferDrawDetachPending()) {
                    com.marrow.bridge.MarrowBridge.attachGbufferDrawListenerIfUnreplaced(hook, true);
                }
            }
        }

        static void detach(ShaderGbufferBridge owner) {
            BridgeHook hook = owner.bridgeHook;
            if (hook != null) {
                com.marrow.bridge.MarrowBridge.detachGbufferDrawListener(hook);
            }
        }

        @Override
        public int onGlBindFramebuffer(int target, int fbo) {
            return owner.interceptBindFramebuffer(target, fbo);
        }

        @Override
        public boolean shouldSuppressBindWrite(Object renderTarget) {
            return owner.shouldSuppressBindWrite(renderTarget);
        }

        @Override
        public void onBeforeDraw() {
            owner.onBeforeDraw();
        }

        @Override
        public void onAfterDraw() {
            owner.onAfterDraw();
        }

        @Override
        public void onGlUniform1i(int location, int value) {
            owner.onGlUniform1i(location, value);
        }

        @Override
        public void onGlUniform3f(int location, FloatBuffer values) {
            owner.onGlUniform3f(location, values);
        }

        @Override
        public void onGlUniform4f(int location, FloatBuffer values) {
            owner.onGlUniform4f(location, values);
        }

        @Override
        public void onGlUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) {
            owner.onGlUniformMatrix4fv(location, transpose, values);
        }

        @Override
        public void onRenderLevelBegin() {
            owner.beginRenderLevel();
        }

        @Override
        public void onRenderLevelEnd() {
            owner.endRenderLevel();
        }

        @Override
        public void onInvalidateUniformCache() {
            owner.invalidateUniformLocationCache();
        }

        @Override
        public void onRenderStage(int mcRenderStage) {
            owner.setRenderStageOverride(mcRenderStage);
        }

        @Override
        public void onRenderType(Object renderTypeOrName, boolean enter) {
            if (renderTypeOrName == null) {
                return;
            }
            String name = String.valueOf(renderTypeOrName);
            int stage = classifyRenderTypeName(name, owner.isInShadowPass());
            if (stage == STAGE_NONE) {
                return;
            }
            owner.setLayerRenderStage(enter ? renderStageForRenderType(name, stage) : -1);
        }
    }

    /**
     * Reflective LWJGL 2 OpenGL callback implementation (Minecraft 1.7.10)
     * resolved once via {@link MethodHandle} with zero compile-time dependency
     * on {@code org.lwjgl.*}.
     *
     * <p>Reuses two direct 16-int scratch {@link IntBuffer}s allocated once at
     * bind time (satisfying LWJGL 2's 16-element buffer check on
     * {@code glGetInteger}) so steady-state calls perform zero allocations.
     */
    public static final class Lwjgl2GlCallbacks implements GlCallbacks {
        private static final int SCRATCH_INTS = MAX_DRAW_BUFFERS;
        static volatile Lwjgl2GlCallbacks lastBound;

        private final MethodHandle glBindFramebuffer;
        private final MethodHandle glBlitFramebuffer;
        private final MethodHandle glDrawBuffers;
        private final MethodHandle glUseProgram;
        private final MethodHandle glViewport;
        private final MethodHandle glActiveTexture;
        private final MethodHandle glBindTexture;
        private final MethodHandle glGetInteger;
        private final MethodHandle glGetIntegerBuf;
        private final MethodHandle glGenFramebuffers;
        private final MethodHandle glDeleteFramebuffers;
        private final MethodHandle glFramebufferTexture2D;
        private final MethodHandle glGetUniformLocation;
        private final MethodHandle glUniformMatrix4;
        private final MethodHandle glUniform1i;
        private final MethodHandle glUniform1f;
        private final MethodHandle glUniform3f;
        private final MethodHandle glUniform4f;
        private final IntBuffer drawBuffersBuf;
        private final IntBuffer intScratchBuf;
        private FloatBuffer matScratchBuf;
        private final AuxGlHandles aux;
        private final HostDiagRing diag;

        private Lwjgl2GlCallbacks(
                MethodHandle glBindFramebuffer,
                MethodHandle glBlitFramebuffer,
                MethodHandle glDrawBuffers,
                MethodHandle glUseProgram,
                MethodHandle glViewport,
                MethodHandle glActiveTexture,
                MethodHandle glBindTexture,
                MethodHandle glGetInteger,
                MethodHandle glGetIntegerBuf,
                MethodHandle glGenFramebuffers,
                MethodHandle glDeleteFramebuffers,
                MethodHandle glFramebufferTexture2D,
                MethodHandle glGetUniformLocation,
                MethodHandle glUniformMatrix4,
                MethodHandle glUniform1i,
                MethodHandle glUniform1f,
                MethodHandle glUniform3f,
                MethodHandle glUniform4f,
                AuxGlHandles aux,
                HostDiagRing diag) {
            this.glBindFramebuffer = glBindFramebuffer;
            this.glBlitFramebuffer = glBlitFramebuffer;
            this.glDrawBuffers = glDrawBuffers;
            this.glUseProgram = glUseProgram;
            this.glViewport = glViewport;
            this.glActiveTexture = glActiveTexture;
            this.glBindTexture = glBindTexture;
            this.glGetInteger = glGetInteger;
            this.glGetIntegerBuf = glGetIntegerBuf;
            this.glGenFramebuffers = glGenFramebuffers;
            this.glDeleteFramebuffers = glDeleteFramebuffers;
            this.glFramebufferTexture2D = glFramebufferTexture2D;
            this.glGetUniformLocation = glGetUniformLocation;
            this.glUniformMatrix4 = glUniformMatrix4;
            this.glUniform1i = glUniform1i;
            this.glUniform1f = glUniform1f;
            this.glUniform3f = glUniform3f;
            this.glUniform4f = glUniform4f;
            this.drawBuffersBuf = ByteBuffer.allocateDirect(SCRATCH_INTS * 4)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer();
            this.intScratchBuf = ByteBuffer.allocateDirect(SCRATCH_INTS * 4)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer();
            this.matScratchBuf = ByteBuffer.allocateDirect(TEXTURE_MATRIX_FLOATS * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer();
            this.aux = aux;
            this.diag = diag;
        }

        /** Binds LWJGL 2 OpenGL entry points from {@code loader}, or returns {@code null} if absent. */
        public static Lwjgl2GlCallbacks bind(ClassLoader loader) {
            return bind(loader, null);
        }

        /** Binds LWJGL 2 OpenGL entry points from {@code loader}, logging failure when {@code diag != null}. */
        public static Lwjgl2GlCallbacks bind(ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : ShaderGbufferBridge.class.getClassLoader();
            try {
                Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, cl);
                Class<?> gl13 = Class.forName("org.lwjgl.opengl.GL13", false, cl);
                Class<?> gl15 = loadClassOptional("org.lwjgl.opengl.GL15", cl);
                Class<?> gl20 = Class.forName("org.lwjgl.opengl.GL20", false, cl);
                Class<?> gl30 = loadClassOptional("org.lwjgl.opengl.GL30", cl);
                Class<?> extFbo = gl30 == null ? loadClassOptional("org.lwjgl.opengl.EXTFramebufferObject", cl) : null;
                Class<?> extBlit = gl30 == null ? loadClassOptional("org.lwjgl.opengl.EXTFramebufferBlit", cl) : null;
                Class<?> extDrawBuffers2 = loadClassOptional("org.lwjgl.opengl.EXTDrawBuffers2", cl);
                Class<?> glContext = loadClassOptional("org.lwjgl.opengl.GLContext", cl);
                Lwjgl2GlCallbacks bound = bindFromClasses(
                        gl11, gl13, gl15, gl20, gl30, extFbo, extBlit, extDrawBuffers2, glContext, diag);
                if (bound != null) {
                    lastBound = bound;
                }
                return bound;
            } catch (ClassNotFoundException | LinkageError e) {
                logInfo(diag, "GBUFFER_LWJGL2_UNAVAILABLE", "LWJGL 2 OpenGL classes unavailable: " + e);
                return null;
            }
        }

        static Lwjgl2GlCallbacks bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> extFbo,
                Class<?> extBlit,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, null, gl20, gl30, extFbo, extBlit, null, null, diag);
        }

        static Lwjgl2GlCallbacks bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl15,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> extFbo,
                Class<?> extBlit,
                Class<?> extDrawBuffers2,
                Class<?> glContext,
                HostDiagRing diag) {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodType bindType = MethodType.methodType(void.class, int.class, int.class);
            MethodType blitType = MethodType.methodType(
                    void.class,
                    int.class, int.class, int.class, int.class,
                    int.class, int.class, int.class, int.class,
                    int.class, int.class);
            try {
                MethodHandle bindFbo = gl30 != null
                        ? findStaticOptional(pub, gl30, "glBindFramebuffer", bindType)
                        : null;
                if (bindFbo == null && extFbo != null) {
                    bindFbo = findStaticOptional(pub, extFbo, "glBindFramebufferEXT", bindType);
                }
                MethodHandle blitFbo = gl30 != null
                        ? findStaticOptional(pub, gl30, "glBlitFramebuffer", blitType)
                        : null;
                if (blitFbo == null && extBlit != null) {
                    blitFbo = findStaticOptional(pub, extBlit, "glBlitFramebufferEXT", blitType);
                }
                if (bindFbo == null || blitFbo == null) {
                    logInfo(diag, "GBUFFER_LWJGL2_NO_FBO", "LWJGL 2 framebuffer bind/blit methods not found");
                    return null;
                }
                MethodHandle drawBufs = pub.findStatic(
                        gl20, "glDrawBuffers", MethodType.methodType(void.class, IntBuffer.class));
                MethodHandle useProg = pub.findStatic(
                        gl20, "glUseProgram", MethodType.methodType(void.class, int.class));
                MethodHandle viewport = pub.findStatic(
                        gl11,
                        "glViewport",
                        MethodType.methodType(void.class, int.class, int.class, int.class, int.class));
                MethodHandle activeTex = pub.findStatic(
                        gl13, "glActiveTexture", MethodType.methodType(void.class, int.class));
                MethodHandle bindTex = pub.findStatic(
                        gl11, "glBindTexture", MethodType.methodType(void.class, int.class, int.class));
                MethodHandle getInt = pub.findStatic(
                        gl11, "glGetInteger", MethodType.methodType(int.class, int.class));
                MethodHandle getIntBuf = pub.findStatic(
                        gl11, "glGetInteger", MethodType.methodType(void.class, int.class, IntBuffer.class));
                MethodType genType = MethodType.methodType(int.class);
                MethodType delType = MethodType.methodType(void.class, int.class);
                MethodType fboTexType = MethodType.methodType(
                        void.class, int.class, int.class, int.class, int.class, int.class);
                MethodHandle genFbo = gl30 != null
                        ? findStaticOptional(pub, gl30, "glGenFramebuffers", genType)
                        : null;
                if (genFbo == null && extFbo != null) {
                    genFbo = findStaticOptional(pub, extFbo, "glGenFramebuffersEXT", genType);
                }
                MethodHandle delFbo = gl30 != null
                        ? findStaticOptional(pub, gl30, "glDeleteFramebuffers", delType)
                        : null;
                if (delFbo == null && extFbo != null) {
                    delFbo = findStaticOptional(pub, extFbo, "glDeleteFramebuffersEXT", delType);
                }
                MethodHandle fboTex2D = gl30 != null
                        ? findStaticOptional(pub, gl30, "glFramebufferTexture2D", fboTexType)
                        : null;
                if (fboTex2D == null && extFbo != null) {
                    fboTex2D = findStaticOptional(pub, extFbo, "glFramebufferTexture2DEXT", fboTexType);
                }
                MethodHandle getUniLoc = findStaticOptional(
                        pub, gl20, "glGetUniformLocation",
                        MethodType.methodType(int.class, int.class, CharSequence.class));
                MethodHandle uniMat4 = findStaticOptional(
                        pub, gl20, "glUniformMatrix4",
                        MethodType.methodType(void.class, int.class, boolean.class, FloatBuffer.class));
                MethodHandle uni1i = findStaticOptional(
                        pub, gl20, "glUniform1i",
                        MethodType.methodType(void.class, int.class, int.class));
                MethodHandle uni1f = findStaticOptional(
                        pub, gl20, "glUniform1f",
                        MethodType.methodType(void.class, int.class, float.class));
                MethodHandle uni3f = findStaticOptional(
                        pub, gl20, "glUniform3f",
                        MethodType.methodType(void.class, int.class, float.class, float.class, float.class));
                MethodHandle uni4f = findStaticOptional(
                        pub, gl20, "glUniform4f",
                        MethodType.methodType(void.class, int.class, float.class, float.class, float.class, float.class));
                AuxGlHandles aux = AuxGlHandles.bind(
                        pub, gl11, gl15, gl20, gl30, extDrawBuffers2, glContext,
                        "OpenGL30", "GL_EXT_draw_buffers2", false);
                return new Lwjgl2GlCallbacks(
                        bindFbo, blitFbo, drawBufs, useProg, viewport, activeTex, bindTex, getInt, getIntBuf,
                        genFbo, delFbo, fboTex2D,
                        getUniLoc, uniMat4, uni1i, uni1f, uni3f, uni4f, aux, diag);
            } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
                logInfo(diag, "GBUFFER_LWJGL2_BIND_FAILED", "LWJGL 2 OpenGL method binding failed: " + e);
                return null;
            }
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            try {
                glBindFramebuffer.invokeExact(target, framebuffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glBindFramebuffer", t);
            }
        }

        @Override
        public void drawBuffers(int[] buffers) {
            drawBuffersBuf.clear();
            if (buffers == null || buffers.length == 0) {
                drawBuffersBuf.put(GL_NONE);
            } else {
                if (buffers.length > SCRATCH_INTS) {
                    throw new IllegalArgumentException("Too many draw buffers: " + buffers.length);
                }
                drawBuffersBuf.put(buffers);
            }
            drawBuffersBuf.flip();
            try {
                glDrawBuffers.invokeExact(drawBuffersBuf);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glDrawBuffers", t);
            }
        }

        @Override
        public void useProgram(int program) {
            try {
                glUseProgram.invokeExact(program);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUseProgram", t);
            }
        }

        @Override
        public void viewport(int x, int y, int width, int height) {
            try {
                glViewport.invokeExact(x, y, width, height);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glViewport", t);
            }
        }

        @Override
        public void activeTexture(int textureUnit) {
            try {
                glActiveTexture.invokeExact(textureUnit);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glActiveTexture", t);
            }
        }

        @Override
        public void bindTexture2D(int texture) {
            try {
                glBindTexture.invokeExact(GL_TEXTURE_2D, texture);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glBindTexture", t);
            }
        }

        @Override
        public void blitDepth(int srcFbo, int dstFbo, int srcWidth, int srcHeight, int dstWidth, int dstHeight) {
            boolean useHint = hasBlitRestoreHint();
            int prevRead = useHint ? blitRestoreHintRead : getInteger(GL_READ_FRAMEBUFFER_BINDING);
            int prevDraw = useHint ? blitRestoreHintDraw : getInteger(GL_FRAMEBUFFER_BINDING);
            try {
                bindFramebuffer(GL_READ_FRAMEBUFFER, srcFbo);
                bindFramebuffer(GL_DRAW_FRAMEBUFFER, dstFbo);
                glBlitFramebuffer.invokeExact(
                        0, 0, srcWidth, srcHeight,
                        0, 0, dstWidth, dstHeight,
                        GL_DEPTH_BUFFER_BIT, GL_NEAREST);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glBlitFramebuffer", t);
            } finally {
                restoreReadDrawFbos(this, prevRead, prevDraw, diag);
            }
        }

        @Override
        public int getBoundFramebuffer() {
            return getInteger(GL_FRAMEBUFFER_BINDING);
        }

        @Override
        public int getBoundReadFramebuffer() {
            return getInteger(GL_READ_FRAMEBUFFER_BINDING);
        }

        @Override
        public int genFramebuffer() {
            if (glGenFramebuffers == null || glDeleteFramebuffers == null || glFramebufferTexture2D == null) {
                return 0;
            }
            try {
                return (int) glGenFramebuffers.invokeExact();
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glGenFramebuffers", t);
            }
        }

        @Override
        public void deleteFramebuffer(int framebuffer) {
            if (glDeleteFramebuffers == null || framebuffer <= 0) {
                return;
            }
            try {
                glDeleteFramebuffers.invokeExact(framebuffer);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glDeleteFramebuffers", t);
            }
        }

        @Override
        public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            if (glFramebufferTexture2D == null) {
                return;
            }
            try {
                glFramebufferTexture2D.invokeExact(target, attachment, textarget, texture, level);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glFramebufferTexture2D", t);
            }
        }

        @Override
        public int getBoundProgram() {
            return getInteger(GL_CURRENT_PROGRAM);
        }

        @Override
        public boolean getViewport(int[] out4) {
            if (out4 == null || out4.length < 4) {
                throw new IllegalArgumentException("out4 must have length >= 4");
            }
            intScratchBuf.clear();
            try {
                glGetIntegerBuf.invokeExact(GL_VIEWPORT, intScratchBuf);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glGetInteger(IntBuffer)", t);
            }
            out4[0] = intScratchBuf.get(0);
            out4[1] = intScratchBuf.get(1);
            out4[2] = intScratchBuf.get(2);
            out4[3] = intScratchBuf.get(3);
            return true;
        }

        @Override
        public int getUniformLocation(int program, String name) {
            if (glGetUniformLocation == null || program <= 0 || name == null) {
                return -1;
            }
            try {
                return (int) glGetUniformLocation.invokeExact(program, (CharSequence) name);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glGetUniformLocation", t);
            }
        }

        @Override
        public void uniformMatrix4fv(int location, int count, boolean transpose, float[] matrices) {
            if (glUniformMatrix4 == null || location < 0 || count <= 0 || matrices == null) {
                return;
            }
            if (count > Integer.MAX_VALUE / 64) {
                throw new IllegalArgumentException("Matrix count overflow: " + count);
            }
            int needed = count * 16;
            if (matrices.length < needed) {
                throw new IllegalArgumentException(
                        "matrices length " + matrices.length + " < count * 16 (" + needed + ")");
            }
            FloatBuffer buf = matScratchBuf;
            if (buf.capacity() < needed) {
                buf = ByteBuffer.allocateDirect(needed * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
                matScratchBuf = buf;
            }
            buf.clear();
            buf.put(matrices, 0, needed);
            buf.flip();
            try {
                glUniformMatrix4.invokeExact(location, transpose, buf);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUniformMatrix4", t);
            }
        }

        @Override
        public void uniform1i(int location, int value) {
            if (glUniform1i == null || location < 0) {
                return;
            }
            try {
                glUniform1i.invokeExact(location, value);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUniform1i", t);
            }
        }

        @Override
        public void uniform2i(int location, int v0, int v1) {
            aux.uniform2i(location, v0, v1, diag, "LWJGL2");
        }

        @Override
        public void uniform1f(int location, float value) {
            if (glUniform1f == null || location < 0) {
                return;
            }
            try {
                glUniform1f.invokeExact(location, value);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUniform1f", t);
            }
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
            if (glUniform3f == null || location < 0) {
                return;
            }
            try {
                glUniform3f.invokeExact(location, x, y, z);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUniform3f", t);
            }
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
            if (glUniform4f == null || location < 0) {
                return;
            }
            try {
                glUniform4f.invokeExact(location, x, y, z, w);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glUniform4f", t);
            }
        }

        private int getInteger(int pname) {
            try {
                return (int) glGetInteger.invokeExact(pname);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glGetInteger", t);
            }
        }

        @Override
        public int getGlInteger(int pname) {
            return getInteger(pname);
        }

        @Override
        public int genTexture() {
            return aux.genTexture(diag, "LWJGL2");
        }

        @Override
        public void deleteTexture(int texture) {
            aux.deleteTexture(texture, diag, "LWJGL2");
        }

        @Override
        public void texImage2D(
                int target, int level, int internalFormat, int width, int height,
                int format, int type, ByteBuffer pixels) {
            aux.texImage2D(target, level, internalFormat, width, height, format, type, pixels, diag, "LWJGL2");
        }

        @Override
        public void texParameteri(int target, int pname, int param) {
            aux.texParameteri(target, pname, param, diag, "LWJGL2");
        }

        @Override
        public void pixelStorei(int pname, int param) {
            aux.pixelStorei(pname, param, diag, "LWJGL2");
        }

        @Override
        public void bindBuffer(int target, int buffer) {
            aux.bindBuffer(target, buffer, diag, "LWJGL2");
        }

        @Override
        public boolean supportsIndexedGlCaps() {
            return aux.supportsIndexedGlCaps();
        }

        @Override
        public boolean isGlCapEnabledIndexed(int cap, int index) {
            return aux.isGlCapEnabledIndexed(cap, index, diag, "LWJGL2");
        }

        @Override
        public void setGlCapEnabledIndexed(int cap, int index, boolean enabled) {
            aux.setGlCapEnabledIndexed(cap, index, enabled, diag, "LWJGL2");
        }

        @Override
        public int getTexLevelParameteri(int target, int level, int pname) {
            return aux.getTexLevelParameteri(target, level, pname, diag, "LWJGL2");
        }

        @Override
        public void vertexAttrib4f(int index, float x, float y, float z, float w) {
            aux.vertexAttrib4f(index, x, y, z, w, diag, "LWJGL2");
        }
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    private static void restoreReadDrawFbos(GlCallbacks gl, int prevRead, int prevDraw, HostDiagRing diag) {
        Throwable first = null;
        try {
            gl.bindFramebuffer(GL_READ_FRAMEBUFFER, prevRead);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "GBUFFER_BLIT_RESTORE_FAILED", "restore GL_READ_FRAMEBUFFER failed: " + t);
            first = t;
        }
        try {
            gl.bindFramebuffer(GL_DRAW_FRAMEBUFFER, prevDraw);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "GBUFFER_BLIT_RESTORE_FAILED", "restore GL_DRAW_FRAMEBUFFER failed: " + t);
            if (first == null) {
                first = t;
            }
        }
        rethrowIfPresent(first);
    }

    private static int[] copyDrawBuffers(int[] buffers) {
        if (buffers == null) {
            return null;
        }
        if (buffers.length > MAX_DRAW_BUFFERS) {
            throw new IllegalArgumentException("Too many draw buffers: " + buffers.length);
        }
        return buffers.clone();
    }

    private static void validateMatrix(float[] m, String name) {
        if (m == null || m.length < 16) {
            throw new IllegalArgumentException(name + " must have length >= 16");
        }
    }

    private static void validateSlice(byte[] buf, int offset, int length, String name) {
        if (buf == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
        if (offset < 0 || length < 0 || buf.length - offset < length) {
            throw new IllegalArgumentException(
                    name + " slice [" + offset + ", " + offset + "+" + length
                            + ") exceeds length " + buf.length);
        }
    }

    private static float normalizeUnitAngle(float angle) {
        if (!Float.isFinite(angle)) {
            return 0.25f;
        }
        double a = (double) angle - Math.floor(angle);
        float f = (float) a;
        if (f >= 1.0f || f <= 0.0f) {
            return 0.0f;
        }
        return f;
    }

    private static float toShadowAngle(float unitSunAngle) {
        float sha = unitSunAngle < 0.5f ? unitSunAngle : (unitSunAngle - 0.5f);
        if (sha >= 0.5f || sha <= 0.0f) {
            return 0.0f;
        }
        return sha;
    }

    private static double snapIntervalResidual(double s, double interval) {
        if (!Double.isFinite(s) || !(interval > 0.0) || !Double.isFinite(interval)) {
            return 0.0;
        }
        double q = s / interval;
        if (Double.isFinite(q) && Math.abs(q) < 4.5e15) {
            double rem = s - Math.floor(q + 0.5) * interval;
            return Double.isFinite(rem) ? rem : 0.0;
        }
        double r = s % interval;
        if (!Double.isFinite(r)) {
            return 0.0;
        }
        double half = interval * 0.5;
        if (r > half) {
            return r - interval;
        }
        if (r < -half) {
            return r + interval;
        }
        return r;
    }

    private static float sanitizeFinite(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) {
            return 0.0f;
        }
        return v >= 1.0f ? 1.0f : v;
    }

    private static int clampInt(int v, int min, int max) {
        if (v < min) {
            return min;
        }
        return v > max ? max : v;
    }

    private static boolean eqAscii(String s, int start, int end, String lowerLiteral) {
        int len = lowerLiteral.length();
        if (end - start != len) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = s.charAt(start + i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != lowerLiteral.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithAscii(String s, int start, int end, String lowerPrefix) {
        int len = lowerPrefix.length();
        if (end - start < len) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = s.charAt(start + i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != lowerPrefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static Class<?> loadClassOptional(String binaryName, ClassLoader loader) {
        try {
            return Class.forName(binaryName, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static MethodHandle findStaticOptional(
            MethodHandles.Lookup lookup, Class<?> owner, String name, MethodType type) {
        try {
            return lookup.findStatic(owner, name, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
            return null;
        }
    }

    private static RuntimeException wrapGlFailure(HostDiagRing diag, String callName, Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        logWarn(diag, "GBUFFER_GL_CALL_FAILED", callName + " failed: " + t);
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        return new IllegalStateException(callName + " failed", t);
    }

    private static void logInfo(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.info(code, message);
        }
    }

    private static void logWarn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }

    private static void putShortLe(byte[] buf, int off, int value) {
        buf[off] = (byte) (value & 0xFF);
        buf[off + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void putIntLe(byte[] buf, int off, int value) {
        buf[off] = (byte) (value & 0xFF);
        buf[off + 1] = (byte) ((value >>> 8) & 0xFF);
        buf[off + 2] = (byte) ((value >>> 16) & 0xFF);
        buf[off + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    private static void putFloatLe(byte[] buf, int off, float value) {
        putIntLe(buf, off, Float.floatToIntBits(value));
    }

    private static void putDoubleLe(byte[] buf, int off, double value) {
        long bits = Double.doubleToLongBits(value);
        putIntLe(buf, off, (int) bits);
        putIntLe(buf, off + 4, (int) (bits >>> 32));
    }

    private static void putMat4Le(byte[] buf, int off, float[] m) {
        for (int i = 0; i < 16; i++) {
            putFloatLe(buf, off + i * 4, m[i]);
        }
    }

    private static void putVec3PaddedLe(byte[] buf, int off, float x, float y, float z) {
        putFloatLe(buf, off, x);
        putFloatLe(buf, off + 4, y);
        putFloatLe(buf, off + 8, z);
        putIntLe(buf, off + 12, 0);
    }

    private static int getUnsignedShortLe(byte[] buf, int off) {
        return (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
    }

    private static int getIntLe(byte[] buf, int off) {
        return (buf[off] & 0xFF)
                | ((buf[off + 1] & 0xFF) << 8)
                | ((buf[off + 2] & 0xFF) << 16)
                | ((buf[off + 3] & 0xFF) << 24);
    }

    private static float getFloatLe(byte[] buf, int off) {
        return Float.intBitsToFloat(getIntLe(buf, off));
    }

    private static double getDoubleLe(byte[] buf, int off) {
        long lo = getIntLe(buf, off) & 0xFFFFFFFFL;
        long hi = getIntLe(buf, off + 4) & 0xFFFFFFFFL;
        return Double.longBitsToDouble(lo | (hi << 32));
    }

    private static void getMat4Le(byte[] buf, int off, float[] m) {
        for (int i = 0; i < 16; i++) {
            m[i] = getFloatLe(buf, off + i * 4);
        }
    }

    private static void getVec3Le(byte[] buf, int off, float[] v) {
        v[0] = getFloatLe(buf, off);
        v[1] = getFloatLe(buf, off + 4);
        v[2] = getFloatLe(buf, off + 8);
    }
}

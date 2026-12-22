# Standalone Vanilla Minecraft 1.7.10 Host (`host/agent17`)

> **Status:** Legacy standalone `host/agent17` design record (superseded by the unified multi-release `host-core` agent in `host/src/`, `MinecraftAdapter17`, merged in `c94cd57` / `38bad80`; see `MARROW_ARCHITECTURE.md`). `host/agent17` was originally merged at `4a88ba0` and was retired and deleted in `8cb914b` (`BLK-023`) after cutting over to `host-core`. Live vanilla `1.7.10` has verified `10/10` cold-start `200 OK` PNG captures (`fboEnable:true`, `0` traps, clean exit `0` in `6.16 s`), `marrow install --prism 1.7.10` (`2a8e370`), and `650` JAR-verified `1.7.10` `MVMAP` entries (`128/188/334`, `70,626 B`, out of `2,990/2,990` [`412,510 B`] verified across all 3 real Mojang client JARs with `0` JAR errors: `650` `1.7.10` + `1,123` `1.21.1` [`271/221/631`, `138,830 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `4a361d74`); remaining world-join parity is tracked under `BLK-009`.
> **Mandate:** 100% standalone. Zero Forge, zero NeoForge, zero ASM, zero Mixin, zero LWJGL3ify, and zero third-party JAR dependencies. Runtime targets Java 8 bytecode (major version `52`) using only `java.base` and `java.instrument`.

## 1. Verified Source Artifacts

| Artifact | Path / Version | Notes |
|---|---|---|
| Vanilla client JAR | `com.mojang:minecraft:1.7.10:client` (`minecraft-1.7.10-client.jar`) | Classfile major `50` (Java 6), SHA-256 `A4FC2284657544E0F4BCC964F927C2FDA3E3A205178ED1D5D58883AAF9780CCE` |
| LWJGL 2 | `org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209` | Compatibility-profile OpenGL (`HOST_FLAG_CORE_GL = 0`), DIK scan codes, bottom-up mouse Y |
| Guava / Gson / Netty | `guava-17.0` (or `15.0`), `gson-2.2.4`, `netty-all-4.0.10.Final`, `netty-1.8.8` | Read-only hierarchy inputs for offline JDK 25 `ClassFile.verify()` |
| Embedded font sheets | `assets/minecraft/textures/font/ascii.png` (`2,516 B`) | `nonlatin_european.png` is absent in vanilla `1.7.10` (`unicode_page_*.png` shipped instead) |

### Key `javap` Corrections vs. Common 1.7.10 Assumptions

Every identifier in this spec was extracted directly via `javap -p -s -c` against `minecraft-1.7.10-client.jar`. Several differ from commonly misremembered SRG/Notch names:

| Concept | Common Assumption | Verified `1.7.10` Symbol & Descriptor |
|---|---|---|
| `Minecraft.framebufferMc` | `bao.at` | `bao.au:Lbmg;` (getter `bao.a()Lbmg;`); `bao.at` is `Lbum;` (stream controller) |
| `Minecraft.shutdownMinecraftApplet` | `bao.h` | `bao.e()V`; `bao.h()I` is `getLimitFramerate` |
| `EntityRenderer.updateFogColor` | `blt.i(F)V` | `blt.j(F)V`; `blt.i(F)V` is `updateLightmap` |
| `ResourceLocation` | `bqy` | `bqx` (`a()Ljava/lang/String;` = path, `b()Ljava/lang/String;` = domain) |
| `IResourceManager` / `IReloadableResourceManager` / `SimpleReloadableResourceManager` | `bqx` / `bqy` | `bqy` / `bqv` / `brg` |
| `IResourcePack` | `bqy` | `bra` (`bqp` = `DefaultResourcePack`, `bqn` = `AbstractResourcePack`) |
| `GuiSelectWorld` | `bdf` | `bdx` (`bdf` is `GuiDisconnected`) |
| `MinecraftServer` task scheduling | `execute(Runnable)` | None in `1.7.10`; `ContentBridge17` drains a `ConcurrentLinkedQueue` inside `MinecraftServer.u()` |
| `Block` / `Item` numeric ID sharing | Separate spaces | `adb.a(Laji;)Ladb;` calls `adb.d(aji.b(block))`; custom blocks must avoid vanilla item IDs `256..422` and `2256..2267` |

## 2. Verified `1.7.10` Obfuscated Symbol Table

### 2.1 Client Core, Renderer, Framebuffer & GUI

| Class | Deobfuscated Name | Super / Interfaces | Verified Fields & Methods |
|---|---|---|---|
| `bao` | `Minecraft` | `implements rk` | Fields: `d:I` (`displayWidth`), `e:I` (`displayHeight`), `f:Lbjf;` (`theWorld`), `g:Lbma;` (`renderGlobal`), `h:Lbjk;` (`thePlayer`), `i:Lsv;` (`renderViewEntity`), `n:Lbdw;` (`currentScreen`), `p:Lblt;` (`entityRenderer`), `r:Lbbv;` (`ingameGUI`), `s:Z` (`skipRenderWorld`), `u:Lbbj;` (`gameSettings`), `w:Ljava/io/File;` (`mcDataDir`), `x:Z` (`inGameHasFocus`), `A:Z` (`running`), `M:Lbao;` (`theMinecraft`), `Q:Lbbr;` (`timer`), `X:Lbsx;` (`theIntegratedServer`), `an:Lbqv;` (`mcResourceManager`), `ap:Ljava/util/List;` (`defaultResourcePacks`), `au:Lbmg;` (`framebufferMc`), `av:Lbpz;` (`textureMapBlocks`). Methods: `a()Lbmg;` (`getFramebuffer`), `ag()V` (`startGame`), `ak()V` (`runGameLoop`), `p()V` (`runTick`), `a(II)V` (`resize`), `e()V` (`shutdownMinecraftApplet`), `k()V` (`shutdown`), `g()V` (`func_147120_f`, calls `Display.update()`), `c()V` (`refreshResources`), `l()V` (`setIngameFocus`), `m()V` (`setIngameNotInFocus`), `a(Lbdw;)V` (`displayGuiScreen`), `al()V` (`func_147116_af` attack), `am()V` (`func_147121_ag` use), `H()Lbsx;` (`getIntegratedServer`), `Q()Lbqy;` (`getResourceManager`), `B()Lbao;` (`getMinecraft`). |
| `bbr` | `Timer` | `Object` | Fields: `b:I` (`elapsedTicks`), `c:F` (`renderPartialTicks`), `d:F` (`timerSpeed`), `e:F` (`elapsedPartialTicks`). Method: `a()V` (`updateTimer`). |
| `bmg` | `Framebuffer` | `Object` | Fields: `a:I` (`framebufferTextureWidth`), `b:I` (`framebufferTextureHeight`), `c:I` (`framebufferWidth`), `d:I` (`framebufferHeight`), `e:Z` (`useDepth`), `f:I` (`framebufferObject`), `g:I` (`framebufferTexture`), `h:I` (`depthBuffer`, `GL_RENDERBUFFER` with `GL_DEPTH_COMPONENT24` `0x81A6` = `33190`). Methods: `a(Z)V` (`bindFramebuffer`), `e()V` (`unbindFramebuffer`), `c(II)V` (`framebufferRender`), `b(II)V` (`createFramebuffer`). |
| `blt` | `EntityRenderer` | `implements bqz` | Fields: `t:Lbao;` (`mc`), `m:F` (`fogColorRed`), `n:F` (`fogColorGreen`), `o:F` (`fogColorBlue`). Methods: `b(F)V` (`updateCameraAndRender`), `a(FJ)V` (`renderWorld`, clears depth via `GL11.glClear(256)` right before `b(FI)V`), `b(FI)V` (`renderHand`), `a(IF)V` (`setupFog`), `j(F)V` (`updateFogColor`), `i(F)V` (`updateLightmap`), `a(II)V` (`createBindFramebuffer`). |
| `bbv` | `GuiIngame` | `extends bbw` | Methods: `a(FZII)V` (`renderGameOverlay`), `b()Lbcc;` (`getChatGUI`). |
| `bca` | `ScaledResolution` | `Object` | Ctor: `(Lbao;II)V`. Methods: `a()I` (`getScaledWidth`), `b()I` (`getScaledHeight`), `e()I` (`getScaleFactor`). |
| `bdw` | `GuiScreen` | `extends bbw` | Ctor: `()V`. Methods: `a(IIF)V` (`drawScreen`), `c()V` (`drawDefaultBackground`), `c_(I)V` (`drawWorldBackground`), `d()Z` (`doesGuiPauseGame`), `a(Lbao;II)V` (`setWorldAndResolution`), `e(Ljava/lang/String;)V` (`setClipboardString`). |
| `bee` | `GuiMainMenu` | `extends bdw implements bcv` | Main title screen. |
| `bdx` | `GuiSelectWorld` | `extends bdw implements bcv` | Singleplayer world selector (`selectWorld.title`). |
| `bdf` | `GuiDisconnected` | `extends bdw` | Ctor: `(Lbdw;Ljava/lang/String;Lfj;)V` (not `GuiSelectWorld`). |
| `bbj` | `GameSettings` | `Object` | Fields: `w:Z` (`pauseOnLostFocus`), `aF:F` (`fovSetting`), `aI:I` (`guiScale`), `U:Lbal;` (`keyBindForward`), `V:Lbal;` (`keyBindLeft`), `W:Lbal;` (`keyBindBack`), `X:Lbal;` (`keyBindRight`), `Y:Lbal;` (`keyBindJump`), `Z:Lbal;` (`keyBindSneak`), `ab:Lbal;` (`keyBindUseItem`), `ad:Lbal;` (`keyBindAttack`), `af:Lbal;` (`keyBindSprint`). |
| `bal` | `KeyBinding` | `implements Comparable` | Field: `h:Z` (`pressed`). Methods: `a()V` (`unPressAllKeys`), `a(IZ)V` (`setKeyBindState`). |

### 2.2 Blocks, Items, Registries & Textures

| Class | Deobfuscated Name | Super / Interfaces | Verified Fields & Methods |
|---|---|---|---|
| `kl` | `Bootstrap` | `Object` | Method: `b()V` (`func_151353_a`, called from `bao.ag()`; invokes `aji.p()`, `alb.e()`, `adb.l()`). |
| `cw` | `RegistryNamespaced` | `extends da implements cs` | Methods: `a(ILjava/lang/String;Ljava/lang/Object;)V` (`addObject`), `a(Ljava/lang/String;)Ljava/lang/Object;` (`getObject`), `a(I)Ljava/lang/Object;` (`getObjectById`), `b(Ljava/lang/String;)Z` (`containsKey`), `b(I)Z` (`containsId`), `b(Ljava/lang/Object;)I` (`getIDForObject`). |
| `aji` | `Block` | `Object` | Static field: `c:Lcw;` (`blockRegistry`). Ctor: `protected aji(Lawt;)V`. Methods: `p()V` (`registerBlocks`, vanilla max ID `175`), `b(Laji;)I` (`getIdFromBlock`), `c(F)Laji;` (`setHardness`), `b(F)Laji;` (`setResistance`), `a(F)Laji;` (`setLightLevel`), `c(Ljava/lang/String;)Laji;` (`setBlockName`), `d(Ljava/lang/String;)Laji;` (`setBlockTextureName`), `a(FFFFFF)V` (`setBlockBounds`), `a(Labt;)Laji;` (`setCreativeTab`), `a(Lrg;)V` (`registerBlockIcons`), `c()Z` (`isOpaqueCube`), `d()Z` (`renderAsNormalBlock`), `w()I` (`getRenderBlockPass`), `b(Lahb;III)V` (`onBlockAdded`), `a(Lahb;IIILaji;I)V` (`breakBlock`), `a(Lahb;IIILyz;IFFF)Z` (`onBlockActivated`). |
| `ajn` | `Blocks` | `Object` | Static final `aji` constants (`a` air, `b` stone, ...). |
| `adb` | `Item` | `Object` | Static field: `e:Lcw;` (`itemRegistry`). Ctor: `public adb()V`. Methods: `l()V` (`registerItems`), `a(Laji;)Ladb;` (`getItemFromBlock`), `d(I)Ladb;` (`getItemById`), `e(I)Ladb;` (`setMaxStackSize`), `f(I)Ladb;` (`setMaxDamage`), `c(Ljava/lang/String;)Ladb;` (`setUnlocalizedName`), `f(Ljava/lang/String;)Ladb;` (`setTextureName`), `a(Labt;)Ladb;` (`setCreativeTab`), `e(Ladd;)Z` (`hasEffect`), `a(Lrg;)V` (`registerIcons`). |
| `ade` | `Items` | `Object` | Static final `adb` constants (`256..422` + records `2256..2267`). |
| `abh` | `ItemBlock` | `extends adb` | Ctor: `(Laji;)V`. Field: `a:Laji;` (`field_150939_a`). |
| `add` | `ItemStack` | `Object` | Fields: `b:I` (`stackSize`), `d:Ldh;` (`stackTagCompound`), `e:Ladb;`, `f:I` (`itemDamage`). Method: `b()Ladb;` (`getItem`). |
| `awt` | `Material` | `Object` | Static fields: `a` air, `d` wood, `e` rock, `f` iron, `s` glass. |
| `abt` | `CreativeTabs` | `Object` | Static fields: `b` building blocks, `f` misc. |
| `rg` / `rf` | `IIconRegister` / `IIcon` | interfaces | `rg.a(Ljava/lang/String;)Lrf;` (`registerIcon`). |
| `bpz` | `TextureMap` | `extends bpp implements bqk, rg` | Static fields: `b:Lbqx;` (`locationBlocksTexture`), `c:Lbqx;` (`locationItemsTexture`). |
| `bmh` | `Tessellator` | `Object` | Static field: `a:Lbmh;` (`instance`). |

### 2.3 Resources & Metadata

| Class | Deobfuscated Name | Super / Interfaces | Verified Fields & Methods |
|---|---|---|---|
| `bqx` | `ResourceLocation` | `Object` | Ctors: `(Ljava/lang/String;Ljava/lang/String;)V`, `(Ljava/lang/String;)V`. Methods: `a()Ljava/lang/String;` (`getResourcePath`), `b()Ljava/lang/String;` (`getResourceDomain`). |
| `bqy` | `IResourceManager` | interface | `a()Ljava/util/Set;`, `a(Lbqx;)Lbqw;`, `b(Lbqx;)Ljava/util/List;`. |
| `bqv` | `IReloadableResourceManager` | `extends bqy` | `a(Ljava/util/List;)V` (`reloadResources`), `a(Lbqz;)V` (`registerReloadListener`). |
| `brg` | `SimpleReloadableResourceManager` | `implements bqv` | `a(Ljava/util/List;)V` (`reloadResources`), `a(Lbra;)V` (`reloadResourcePack`). |
| `bqw` | `IResource` | interface | `b()Ljava/io/InputStream;` (`getInputStream`). |
| `bra` | `IResourcePack` | interface | `a(Lbqx;)Ljava/io/InputStream;` (`getInputStream`), `b(Lbqx;)Z` (`resourceExists`), `c()Ljava/util/Set;` (`getResourceDomains`), `a(Lbrw;Ljava/lang/String;)Lbru;` (`getPackMetadata`), `a()Ljava/awt/image/BufferedImage;` (`getPackImage`), `b()Ljava/lang/String;` (`getPackName`). |
| `bqp` | `DefaultResourcePack` | `implements bra` | Vanilla built-in pack. |
| `bqn` | `AbstractResourcePack` | `implements bra` | Package-private static: `a(Lbrw;Ljava/io/InputStream;Ljava/lang/String;)Lbru;` (`readMetadata`). |
| `brw` / `bru` / `bsg` | `IMetadataSerializer` / `IMetadataSection` / `PackMetadataSection` | classes / interface | `bsg` holds `a:Lfj;` (description) and `b:I` (`packFormat`). |
| `brs` / `de` | `Locale` / `StringTranslate` | `Object` | `brs.a(Lbqy;Ljava/util/List;)V` loads `assets/<domain>/lang/<locale>.lang`. |

### 2.4 World, Server, Entities, Chat & Commands

| Class | Deobfuscated Name | Super / Interfaces | Verified Fields & Methods |
|---|---|---|---|
| `net/minecraft/server/MinecraftServer` | `MinecraftServer` | `implements ac, Runnable, rk` | Methods: `u()V` (`tick`), `r()V` (`initiateShutdown`), `a(Z)V` (`saveAllChunks`), `a(Ljava/lang/String;Ljava/lang/String;JLahm;Ljava/lang/String;)V` (`loadAllWorlds`), `a(I)Lmt;` (`worldServerForDimension`), `J()Lab;` (`getCommandManager`), `ah()Loi;` (`getConfigurationManager`), `B()Ljava/lang/String;` (`getMinecraftVersion` -> `"1.7.10"`). |
| `bsx` | `IntegratedServer` | `extends MinecraftServer` | Singleplayer server (`bao.H()`). |
| `ahb` | `World` | `implements ahl` | Field: `t:Laqo;` (`provider`). Methods: `d(IIILaji;II)Z` (`setBlock`), `J()J` (`getWorldTime`), `j(F)F` (`getRainStrength`), `h(F)F` (`getWeightedThunderStrength`). |
| `aqo` | `WorldProvider` | `Object` | Field: `i:I` (`dimensionId`: `0` overworld, `-1` nether, `1` end). |
| `mt` | `WorldServer` | `extends ahb` | Field: `b:Lms;` (`theChunkProviderServer`). |
| `apx` | `Chunk` | `Object` | Fields: `e:Lahb;` (`worldObj`), `g:I` (`xPosition`), `h:I` (`zPosition`). Methods: `c()V` (`onChunkLoad`), `d()V` (`onChunkUnload`). |
| `ms` | `ChunkProviderServer` | `implements apu` | `c(II)Lapx;` (`loadChunk`, invokes `apx.c()`), `d()Z` (`unloadQueuedChunks`, invokes `apx.d()`). |
| `oi` | `ServerConfigurationManager` | `Object` | Field: `e:Ljava/util/List;` (`playerEntityList`). Methods: `a(Lej;Lmw;)V` (`initializeConnectionToPlayer`), `e(Lmw;)V` (`playerLoggedOut`), `a(Lmw;I)V` (`transferPlayerToDimension`). |
| `sa` / `sv` / `yz` / `mw` / `bjk` | `Entity` / `EntityLivingBase` / `EntityPlayer` / `EntityPlayerMP` / `EntityClientPlayerMP` | hierarchy | `sa`: `p,q,r:D` (`prevPos`), `s,t,u:D` (`pos`), `v,w,x:D` (`motion`), `y,z:F` (`yaw,pitch`), `A,B:F` (`prevYaw,prevPitch`), `o:Lahb;`, `y()I` (`getEntityId`). `sv`: `aS()F` (`getHealth`), `e(F)V` (`setRotationYawHead`). `yz`: `bm:Lyx;` (`inventory`, `yx.c:I` = `currentItem`), `bE:Lyw;` (`capabilities`, `b` flying, `c` allowFlying, `a(F)V` `setFlySpeed`), `bQ()Lzr;` (`getFoodStats`, `zr.a()I` `getFoodLevel`). `mw`: `a:Lnh;` (`playerNetServerHandler`, `nh.a(DDDFF)V` `setPlayerLocation`), `a(DDD)V`. `bjk`: `a(Ljava/lang/String;)V` (`sendChatMessage`), `b(Lfj;)V` (inherited from `blk`, `addChatMessage`). |
| `fq` / `fj` | `ChatComponentText` / `IChatComponent` | `extends fe` / interface | `fq(Ljava/lang/String;)V`. |
| `ab` / `ac` / `z` | `ICommandManager` / `ICommandSender` / `CommandHandler` | interfaces / `implements ab` | `ab.a(Lac;Ljava/lang/String;)I` (`executeCommand`). |

### 2.5 LWJGL `2.9.4-nightly-20150209`

| Class | Verified Methods |
|---|---|
| `org/lwjgl/opengl/Display` | `create()V`, `create(Lorg/lwjgl/opengl/PixelFormat;)V`, `destroy()V`, `update()V`, `wasResized()Z`, `getWidth()I`, `getHeight()I`, `isCreated()Z`, `isActive()Z`, `isCloseRequested()Z`, `setLocation(II)V`, `sync(I)V` |
| `org/lwjgl/input/Keyboard` | `isCreated()Z`, `isKeyDown(I)Z`, `next()Z`, `getEventKey()I`, `getEventKeyState()Z`, `getEventCharacter()C` |
| `org/lwjgl/input/Mouse` | `isCreated()Z`, `isButtonDown(I)Z`, `getX()I`, `getY()I`, `getDWheel()I`, `isGrabbed()Z`, `setGrabbed(Z)V` |

## 3. Bytecode Hook Points & Ordering

| Target Class | Method & Descriptor | Point | Bridge Call | Notes |
|---|---|---|---|---|
| `bao` | `ag()V` | `TAIL` | `MarrowBridge.onInit(this, 10710)` | Runs after GL context, `bmg`, and initial `refreshResources` |
| `bao` | `ag()V` | `BEFORE_INVOKE` `Display.create` | `MarrowBridge17.onBeforeDisplayCreate()` | Only when `-Dmarrow.headless=true`; calls `Display.setLocation(-10000, -10000)` |
| `bao` | `ak()V` | `HEAD` | `MarrowBridge.onFrameBegin(this)` | Updates `frameIndex`, `dt`, `partialTick`, polls control when agent |
| `bao` | `ak()V` | `BEFORE_INVOKE` `bao.g()V` | `MarrowBridge.onHud(this, 0f, 10710)` | Runs on FBO `0` after `bmg.c(d, e)` blit and before `Display.update()` (matches `BLK-007` ordering because `runtime` binds FBO `0` before `ui.flush_gpu`) |
| `bao` | `ak()V` | `TAIL` | `MarrowBridge.onFrameEnd(this)` | Dispatches `HOOK_FRAME_END` |
| `bao` | `p()V` | `TAIL` | `MarrowBridge.onTick(this, 10710)` | Polls LWJGL 2 input, drains `CmdRing`, applies `VirtualInput` and `OUT_QUIT` |
| `bao` | `a(II)V` | `TAIL` | `MarrowBridge.onResize(this, w, h)` | Syncs framebuffer size and dispatches `HOOK_RESIZE` |
| `bao` | `e()V` | `HEAD` | `MarrowBridge.onShutdown(this)` | Runs before `Display.destroy()` and `System.exit(0)` |
| `blt` | `b(F)V` | `TAIL` | `MarrowBridge.onScreenOverlay(this, null, 0, 0, pt, 10710)` | Syncs `partialTick` and `OFF_MC_SCREEN_OPEN` |
| `blt` | `a(FJ)V` | `HEAD` | `MarrowBridge17.onWorldPre(this, pt)` | Captures camera, world state, and GL11 matrices; dispatches `HOOK_WORLD_GBUFFER` |
| `blt` | `a(FJ)V` | `BEFORE_INVOKE` `GL11.glClear(I)V` (`sipush 256`) | `MarrowBridge.onWorldPost(this, null, null, 10710)` | Fires before `GL_DEPTH_BUFFER_BIT` clear for `renderHand` so world depth stays intact; dispatches `HOOK_WORLD_RENDER_INSTANCED` and `HOOK_WORLD_POST` |
| `blt` | `j(F)V` | `TAIL` | `MarrowBridge17.onFogColor(this)` | Fast-paths on `(fogOverrideRgba & 0xFF) == 0`; blends `blt.m/n/o` via `MarrowBridge.blendFog` and calls `GL11.glClearColor(r, g, b, 0f)` |
| `aji` | `p()V` | `TAIL` | `MarrowBridge17.onRegisterBlocks()` | Registers `MarrowProxyBlock17` entries from `MCNT` |
| `adb` | `l()V` | `TAIL` | `MarrowBridge17.onRegisterItems()` | Registers matching `MarrowProxyBlockItem17` and standalone `MarrowProxyItem17` entries |
| `brg` | `a(Ljava/util/List;)V` | `HEAD` | `MarrowBridge17.onReloadResources(this, list)` | Injects `VirtualPack17` and refreshes streamed Minecraft fonts |
| `apx` | `c()V` / `d()V` | `TAIL` / `HEAD` | `MarrowBridge17.onChunkLoad(this)` / `onChunkUnload(this)` | Emits `EV_CHUNK_LOAD` / `EV_CHUNK_UNLOAD` with `(cx, cz, dimId)` |
| `net/minecraft/server/MinecraftServer` | `u()V`, `a(String,String,J,ahm,String)V`, `a(Z)V` | `TAIL`, `TAIL`, `HEAD` | `onServerTick`, `onWorldEvent(25)`, `onWorldEvent(26)` | Drains queued server-thread `CmdRing` tasks inside `u()` |
| `oi` | `a(Lej;Lmw;)V`, `e(Lmw;)V` | `TAIL`, `HEAD` | `onPlayerJoin(mw)`, `onPlayerLeave(mw)` | Emits `EV_PLAYER_JOIN` / `EV_PLAYER_LEAVE` |
| `z` | `a(Lac;Ljava/lang/String;)I` | `HEAD` | `onCommandExec(sender, cmd, 10710)` | Writes UTF-8 command to `OFF_STATUS_BUF` and emits `EV_COMMAND_EXEC` |

## 4. `ClassFilePatcher` (JVMS-4.1, Zero ASM)

`host/agent17/com/marrow/host17/ClassFilePatcher.java` implements a self-contained `.class` parser, injector, and subclass generator:

- **Constant pool:** Parses all JVMS tags (`1, 3..12, 15..20`), accounts for 2-slot `Long`/`Double` entries, and deduplicates appended `Utf8`, `Integer`, `Class`, `NameAndType`, `Methodref`, and `Fieldref` entries.
- **Single-pass relocation:** Builds `slotMap[oldPc]` (start of inserted `BEFORE` snippet) and `instrMap[oldPc]` (start of original instruction). Relocates s16/s32 relative branches (rejecting s16 overflow), re-pads `tableswitch`/`lookupswitch` to 4-byte boundaries, decodes `wide` prefixes, keeps `HEAD` outside any `[0, ...)` exception handler, and remaps `LineNumberTable`, `LocalVariableTable`, `LocalVariableTypeTable`, and `StackMapTable` (promoting `same_frame` `0..63` to `251` and `same_locals_1_stack_item` `64..127` to `247` past delta `63`, and remapping `uninitialized_variable_info` tag `8` offsets).
- **ProGuard dead-local restoration:** Mojang's ProGuard pass in `1.7.10` aggressively emits `chop_frame` (`248..250`) entries right before `return` (for example dropping `this` in `apx.c()`, `bao.ag()`, `bao.ak()`, and `w`/`h` in `bao.a(II)`). For non-`<init>` methods whose non-`HEAD` hooks read parameter slots that are never written anywhere in the method body, `ClassFilePatcher` tracks the full `StackMapTable` local list from entry and restores those immutable parameter slots to their entry verification types so every patched class passes strict JVMS 4.10.1 verification (no inference fallback).
- **Generated proxy subclasses (major `52`, branch-free):**
  - `com.marrow.host17.MarrowProxyBlock17 extends aji` (`marrowDefId`, `c()`, `d()`, `w()`, `b(Lahb;III)V`, `a(Lahb;IIILaji;I)V`, `a(Lahb;IIILyz;IFFF)Z`).
  - `com.marrow.host17.MarrowProxyItem17 extends adb` (`marrowDefId`, `e(Ladd;)Z` preserving enchantment glint).
  - `com.marrow.host17.MarrowProxyBlockItem17 extends abh` (`marrowDefId`).
  - `com.marrow.host17.MarrowCursorScreen17 extends bdw` (`d()Z` returns `false` so singleplayer does not pause; no-op `drawScreen`/`drawDefaultBackground`/`drawWorldBackground`).

## 5. `MarrowNative` JNI Contract

`host/agent17/com/marrow/bridge/MarrowNative.java` is packaged alongside the shared `MarrowBridge.class` and `MarrowBridge17.class` inside `META-INF/marrow-bridge17.jar` and appended to the bootstrap classloader by `MarrowAgent17.premain`. `MarrowNative.loadLibrary(String)` calls `System.load` from `MarrowNative` itself so native symbols bind to the bootstrap classloader.

Signatures match `packages/engine/sys/c/jni_bridge.c` (commit `6eb2683`, zero-JDK-header C11 forwarders):

| Java Method (`com.marrow.bridge.MarrowNative`) | C11 Export (`jni_bridge.c`) | Notes |
|---|---|---|
| `int abiVersion()` | `Java_com_marrow_bridge_MarrowNative_abiVersion(env, cls)` | Returns `1` |
| `int init(long frameAddr, long glLoader)` | `..._init(env, cls, jlong, jlong)` | Host passes `glLoader = 0`; `gl_dispatch.c` resolves `wglGetProcAddress` / `glXGetProcAddress` / `dlsym` |
| `void shutdown()` | `..._shutdown(env, cls)` | Never calls Win32 `FreeLibrary` |
| `int dispatch(long frameAddr, long hookBit)` | `..._dispatch(env, cls, jlong, jlong)` | Returns `OUT_*` flags |
| `void onResize(long frameAddr, int w, int h)` | `..._onResize(env, cls, jlong, jint, jint)` | Rejects negative dimensions |
| `int pollControl(long frameAddr)` | `..._pollControl(env, cls, jlong)` | Polls loopback agent server |
| `long query(long kind, long arg, long outAddr, long outCap)` | `..._query(env, cls, jlong, jlong, jlong, jlong)` | Two-step `(0, 0)` sizing probe |
| `int threadEnter()` / `void threadLeave()` / `int lastTrap()` | `..._threadEnter` / `..._threadLeave` / `..._lastTrap` | Worker TLS and trap telemetry |
| `long directBufferAddress(ByteBuffer buf)` | `..._directBufferAddress(env, cls, jobject)` | Calls `JNINativeInterface_` slot `230` (`GetDirectBufferAddress`) |
| `int mmapClot(int slot, byte[] pathUtf8)` | `..._mmapClot(env, cls, jint, jbyteArray)` | Max path `4096 B` |
| `int reloadMod(int slot, byte[] dllUtf8, byte[] shadowUtf8)` | `..._reloadMod(env, cls, jint, jbyteArray, jbyteArray)` | `shadowUtf8` may be `null`; max `4096 B` each |
| `int setConfig(byte[] keyUtf8, byte[] valUtf8)` | `..._setConfig(env, cls, jbyteArray, jbyteArray)` | Forwards `flags = 0`; max key `4096 B`, max val `1 MiB` (`HOST_FLAG_HEADLESS` and `HOST_FLAG_AGENT` are passed via `OFF_HOST_FLAGS` in `HostFrame`) |

## 6. Runtime Buffers, Fonts, Content & Virtual Pack

- **128-byte aligned direct buffers (`Host17Runtime`):** Allocates `ByteBuffer.allocateDirect(size + 128)` for `HostFrame` (`4,096 B`), `EventRing` (`65,536 B`), `CmdRing` (`65,536 B`), and `PacketArena` (`262,144 B`), slices each to a 128-byte native boundary using `directBufferAddress`, holds strong references to the raw backing buffers for process lifetime, and mirrors `HostAbi` offsets 1:1 with `MC_1_7_10 = 10710` and `OFF_DEPTH_IS_RBO = 1` whenever `bmg.e && bmg.h > 0`.
- **Font & JAR streaming (matches `5eef7cf`):** On boot (`onInit`) and resource reload (`onReloadResources`), `Host17Runtime.streamMinecraftFonts` reads `assets/minecraft/textures/font/ascii.png` (and `nonlatin_european.png` if present) from the active `IResourceManager` (`bqy`) or the client JAR, encodes lowercase hex (capped at `512 KiB` raw / `1 MiB` hex), deduplicates by `xxh64`, and emits `ui.mc_font_ascii_hex`, `ui.mc_font_nonlatin_hex`, and `ui.mc_jar_path` (when ending in `.jar`).
- **Virtual resource pack (`VirtualPack17`):** `java.lang.reflect.Proxy` implementing `bra` (`IResourcePack`), injected into `SimpleReloadableResourceManager.a(List)` with traversal guards (`..`, `\`, NUL, leading `/`, `:`), serving `pack.mcmeta` (`pack_format: 1`) via `bqn.a(brw, InputStream, String)`. For `lang/*.lang`, serves exact `.lang`, lowercase `.lang`, or translates modern flat `lang/*.json` (`block.*` -> `tile.*.name`, `item.*` -> `item.*.name`, `entity.*` -> `entity.*.name`, `biome.*` -> `biome.*.name`, `effect.*` -> `potion.*`).
- **Content & commands (`ContentBridge17`):** Parses `MCNT` v1 (`SECT_CONTENT_DEFS = 10`, including `MSHP` shapes). Allocates free block/ItemBlock IDs from `176..255`, `423..2255`, and `2268..4095`, and standalone item IDs from `4096..31999`. Handles `CMD_SET_BLOCK`, `CMD_BLOCK_BATCH`, `CMD_CHAT`, `CMD_EXEC`, `CMD_TELEPORT`, `CMD_CURSOR`, `CMD_OPEN_SCREEN`, `CMD_SELECT_HOTBAR`, and `CMD_CLIPBOARD`. Server-side commands queue onto `ConcurrentLinkedQueue` and drain in `MinecraftServer.u()`. Shutdown requests use the canonical wire flag `OUT_QUIT = 1 << 5` (there is no separate `CMD_QUIT` opcode in `packages/core/wire/lib.blood`), invoking `bao.k()` on client or `MinecraftServer.r()` on dedicated server.
- **LWJGL 2 input & steering (`Adapter17`):** Translates LWJGL 2 DIK scan codes to GLFW keycodes for `OFF_KEY_BITMAP` and `EV_KEY`, flips `Mouse.getY()` from bottom-up to top-down, and drives `bbj` `KeyBinding.h` + `bao.al()`/`am()` + `yz.bE` flight capabilities for `OUT_MOVEMENT_OVERRIDE` / `OUT_SET_ANGLES`. Captures `GL_MODELVIEW_MATRIX` and `GL_PROJECTION_MATRIX` via `GL11.glGetFloat` and computes 4x4 cofactor inverses in pure Java 8 (no JOML).

## 7. Build & Verification Receipt

Historical command (retired in `8cb914b`; current builds run `host/src/build-core.ps1` or `host/src/build-core.sh`):

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\host\agent17\build.ps1
```

| Check | Command / Scope | Result |
|---|---|---|
| Compile bridge & agent | JDK `25.0.1` `javac --release 8 -Xlint:all,-options -Werror` (`-options` suppresses only the JDK 25 obsolete-source-8 banner, matching `host/build.ps1`) | Exit `0`, `0` warnings; `marrow-bridge17.jar` (`8,648 B`), `marrow-agent17.jar` (`109,394 B`, untracked in `host/agent17/build/`) |
| `Host17SelfTest` | ABI/xxh64/packBlockPos, live-executed patched `StressTarget` (`tableswitch`, `lookupswitch`, `try` at PC `0`, `wide iinc`, `long`/`double` CP, `BEFORE_INVOKE`/`AFTER_INVOKE`), 128 B alignment, `EventRing`/`CmdRing` wrap & corrupt rejection, real `ascii.png` (`2,516 B`) hex streaming + dedup, `VirtualPack17`, `MCNT` + ID allocation + server queue, `Adapter17` DIK->GLFW + 4x4 inverse | `112 passed, 0 failed` |
| Live `-javaagent` smoke | `java -javaagent:marrow-agent17.jar ... Host17SelfTest --agent-smoke` | `3 passed, 0 failed` (`MarrowBridge`, `MarrowBridge17`, `MarrowNative` all on bootstrap CL) |
| `Host17Verify25` | JDK 25 `ClassFile.verify()` over `26` real `1.7.10` hierarchy JARs on all `9` patched vanilla classes + headless `bao` (both native v50 and strict v51), all `4` generated proxy subclasses, and JAR audit (every `.class` major `52`, only `java/*` and `com/marrow/*` refs) | `613 passed, 0 failed` |

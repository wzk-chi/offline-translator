# CI 构建加速、签名与相关排坑记录

本文记录本项目在 fork 仓库（`wzk-chi/offline-translator`）搭建 GitHub Actions 加速构建、固定签名、应用包名修改过程中遇到的问题与原因，供后续维护参考。

## 1. CI 触发方式与 `build.yml` 写法

### push 到任意分支都会触发 GitHub 校验 workflow
- **现象**：提交里只要改了 `.github/workflows/build.yml`，即使 workflow 只声明了 `workflow_dispatch`（手动触发），GitHub 也会在 push 事件里生成一条名为 `.github/workflows/build.yml` 的 `failure` 记录。
- **原因**：这是 GitHub 的语法校验机制，并不是 workflow 被配置成了 push 触发，无需惊慌，确认手动触发（`workflow_dispatch`）能正常 dispatch 即可。
- **本项目约定**：workflow 只保留 `workflow_dispatch`（`build_type`: `debug` / `release`，`abi`: `arm64-v8a` / `armeabi-v7a` / `all`），推送代码本身不会触发任何构建。

### 已装好的 pre-commit 钩子与本地的构建约束
- **规则**：本机严禁执行 `./gradlew` 等本地编译/安装构建，构建一律走 GitHub Actions，且必须由用户明确要求才触发。
- 仓库 `.pre-commit-config.yaml` 配置了 `./gradlew ktlintFormat` / `ktlintCheck` / `detekt`，但本机未安装该 pre-commit hook（只有默认的 `.git/hooks/pre-commit.sample`），所以 `git commit` 不会偷偷跑 Gradle。

## 2. GitHub Actions 表达式与 YAML 语法坑

### job 级 `if` 不支持 `matrix` 上下文
- **现象**：
  ```
  failed to parse workflow: Unrecognized named-value: 'matrix'
  ```
  在 `jobs.<job_id>.if:` 中写 `${{ inputs.abi == 'all' || matrix.abi == inputs.abi }}` 会被 GitHub 拒绝，workflow 直接无法 dispatch。
- **原因**：GitHub Actions 里 `matrix` 上下文不能在 job 级别的 `if` 中引用。
- **正确做法**：在 `jobs.<job_id>.strategy.matrix.include` 里展开出所有矩阵项，然后在**步骤级别（step-level `if`）**用 `inputs.abi == 'all' || matrix.abi == inputs.abi` 过滤未选中的 ABI 步骤。未选中的 job 不会执行具体任务，只会生成一条 0 秒的空壳记录。

### YAML 文件行尾不能连写两条语句
- 此前遇到过 `<string>` / `if:` 和 `uses:` 挤在同一行导致 YAML 解析失败。改完 `build.yml` 后先用本地 YAML 解析器（如 Gradle 发行版里自带的 SnakeYAML）做语法检查，不需要跑本地编译。

## 3. CI 构建慢的原因与加速配置

### 慢在哪里
原始 CI 手动 arm64 Debug 构建一次需要 **26 分钟**：
- `buildBindingsAarch64`（Rust 主库 `libbindings.so`）：约 **10m50s**，外加克隆 36 个 git submodule（mupdf、espeak-ng、MNN、slimt 等）。
- `buildModelConverterAarch64`（`libmodel_converter.so`）：约 **8m04s**，独立 Cargo 项目，把 MNN/protobuf 再编一遍。
- `buildUniffiBindgen`（host 端生成绑定）：约 **1m58s**。
- Kotlin 编译、打包、Dex：仅约 **2m50s**。
- 瓶颈在于：`docker run --rm` 每次在全新容器里跑，`Cargo` 缓存、`~/.cargo/git`、Gradle 缓存和 Cargo `target/` 全部丢弃；且 Rust 默认强制用 `release` profile（含 `lto = "thin"`）。

### 缓存挂载注意事项
- **不能直接把宿主机目录挂载到 `/home/vagrant/.cargo`**：会把镜像里预装在该目录 `bin/` 下的 `cargo`、`rustup`、`cargo-ndk` 可执行文件全部遮挡住，导致构建找不到 cargo。
- **正确做法**：只把宿主机工作区下的 `.ci-cache/cargo-home/registry` 和 `.ci-cache/cargo-home/git` 分别挂载到容器对应的子目录（`registry` 和 `git`），并显式传入 `-e CARGO_HOME=/home/vagrant/.cargo`、`-e GRADLE_USER_HOME=/.gradle`（非 root 用户运行时 `$HOME` 不一定指向 `/home/vagrant`）。
- **缓存容量**：公共仓库 Actions 缓存软配额是 **10 GB**（fork 独立计算，不共享上游额度；公共仓库 Actions 分钟数免费）。
  - 用 `actions/cache` 的 `restore-keys` 做前缀回退（如 `rust-target-arm64-v8a-debug-`），不同 commit 改源码后能命中上一版缓存做增量编译。
  - 归档前删掉 Cargo 的 `incremental` 目录减小体积；实测 3 组缓存总共不到 1 GB。

### `hashFiles()` 在缓存 post 阶段报错
- **现象**：构建本身 `BUILD SUCCESSFUL`，APK 也已上传，但整个 run 最后显示 `failure`：
  ```
  Post Restore Rust target cache:
  hashFiles(...) failed. Fail to hash files under directory '/home/runner/work/...'
  ```
- **原因**：`key` 里写了 `hashFiles('app/src/main/bindings/**', ...)`。构建后 `bindings` 目录下多出几十万个 `target/` 产物，文件属主和权限因容器内外差异较复杂，post 阶段 GitHub Runner 重新计算 `hashFiles` 扫描这些文件时失败。
- **正确做法**：`hashFiles` **只匹配源码与清单文件**（如 `Cargo.toml`、`Cargo.lock`、`src/**/*.rs`），绝不用 `/**` 把整个 `target/` 卷进去。

### `-PskipModelConverter` 传裸参数不生效
- **现象**：`./gradlew assembleDebug -PskipModelConverter` 仍然执行了 `buildModelConverter`。
- **原因**：Gradle 命令行里 `-Pname`（不带 `=value`）会把属性值设为**空字符串 `""`**，而不是 `"true"`；`"".toBoolean()` 是 `false`。
- **正确做法**：脚本里传 `-PskipModelConverter=true`，同时 Kotlin DSL 判断兼容空串：
  ```kotlin
  val skipModelConverter = project.findProperty("skipModelConverter")?.toString().let { it == "" || it.toBoolean() }
  ```
  另外加 `onlyIf { false }` 和打包前删除 `jniLibs` 中残留的 `libmodel_converter.so`，防止增量/旧构建残留把库打进 APK。

### Debug 构建使用 Cargo dev profile
- 在 `app/build.gradle.kts` 中支持 `-PcargoProfile=debug`（Cargo `dev` profile：`opt-level = 1`、无 LTO），任务输入属性 `cargoProfile` 需传入该变量名，否则切换 profile 会误判任务 UP-TO-DATE。
- 注意保持 profile 名为内置的 `debug` / `release`（Cargo 里 debug 的目录名也叫 `debug`），不能用自定义名字，因为 `espeak-sys` / `slimt-sys` 等 crate 的 `build.rs` 靠 `PROFILE` 环境变量匹配目录名。
- 效果对比（arm64 Debug）：
  - 首次无缓存（跳 converter + dev profile）：Gradle 构建 **11m19s**；
  - 第二次起命中 Rust 缓存（仅改 Kotlin）：Gradle 构建 **5m22s ~ 5m36s**。
  - 若切换 profile（`cargoProfile` 属性变化）会触发 Rust 增量重编，耗时约 3~4 分钟。

### 跳过 `libmodel_converter.so` 后防卡死
- `MigrationGate` 启动时若检测到需要迁移的旧 `.onnx` 模型，会阻塞在“正在优化模型”界面直到转换完成。若 APK 里没有 `libmodel_converter.so`，调用 JNI 会抛 `UnsatisfiedLinkError`。
- 处理：`ModelConverterJni` 捕获 `UnsatisfiedLinkError` 暴露 `isAvailable`；`MigrationGate` 在 `!ModelConverterJni.isAvailable` 时按“删除全部旧 ONNX”逻辑调用 `discardMigration` 放行。
- **副作用**：若设备上确实存在未迁移的旧 ONNX 模型，这类包启动会把它们删掉（之后需从目录下载 MNN 模型）。全新安装的设备 `plan size=0`，不受影响。

## 4. APK 签名与固定签名问题

### 原版 CI 的 release 包默认是未签名的
- `buildTypes.release` 未配置 `signingConfig` 时，AGP 产出的是 `app-*-release-unsigned.apk`，直接 `adb install` 报 `INSTALL_PARSE_FAILED_NO_CERTIFICATES`。
- 上游正式做法：CI 出未签名包 → 本地 `./fetch-release-apks.sh` → `./sign-apk.sh keystore.jks storepass keypass alias`（zipalign + apksigner），签名私钥不进 CI。

### 临时 debug 密钥每次 CI 都不一样
- **现象**：给 `release` 配 `signingConfigs.getByName("debug")` 后，每一次 CI 产物的 debug key 都不同，导致下一次安装仍报：
  ```
  Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package ... signatures do not match]
  ```
- **原因**：`docker run --rm` 每次新建容器，AGP 在容器内临时生成 `~/.android/debug.keystore` 用完即删。

### 固定签名方案（当前采用）
- 本地生成固定 keystore：
  ```bash
  keytool -genkeypair -v -keystore translator-keystore.jks -storetype PKCS12 \
    -keyalg RSA -keysize 2048 -validity 10000 -alias translator \
    -storepass <PASS> -keypass <PASS>
  ```
- GitHub Secrets 配置 4 个值：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。
- Gradle（`app/build.gradle.kts`）在 `System.getenv("SIGNING_KEYSTORE")` 存在时，给 `debug` 和 `release` 都配置同一个 `ciSigning`。
- Workflow 在构建前将 `KEYSTORE_BASE64` 解码到 `$RUNNER_TEMP/ci-keystore.jks`，以**只读**方式 `-v ...:/tmp/ci-keystore.jks:ro` 挂载进容器，通过 `-e SIGNING_*` 传入密码等参数，构建收尾清理临时 keystore。
- 效果：CI 产出的 debug 和 release 永远同一个签名，互相覆盖安装不会丢数据，也不会进仓库或镜像。
- 本地文件位置：`C:\Users\13356\.keystores\translator-keystore.jks` 与 `translator-keystore-info.txt`（务必成对备份）。

### 替换签名时的应用数据备份教训
- **adb `-k` 不能跨签名保留数据**：`adb uninstall -k` 会提示无法跨签名保留，强行执行仍报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
- **跨签名保留数据的正确备份方式**：先在设备内由有权限的 shell 写文件，再把 `run-as` 的解包目标写对：
  ```bash
  adb shell "run-as <pkg> sh -c 'tar -cf - -C /data/user/0/<pkg> files shared_prefs' > /data/local/tmp/backup.tar"
  adb uninstall <pkg>
  adb install new.apk
  MSYS_NO_PATHCONV=1 adb shell "run-as <pkg> tar -xf /data/local/tmp/backup.tar -C /data/user/0/<pkg>"
  adb shell rm /data/local/tmp/backup.tar
  ```
  注意 Windows Git Bash 会把 `/data/local/tmp/...` 改写成 `C:/Program Files/Git/...`，管道或路径处理需加 `MSYS_NO_PATHCONV=1` 或放在双引号里的远端 shell 执行。
- **血的教训**：在 `run-as` 内部重定向 `> /data/local/tmp/backup.tar` 会以 App 身份写系统目录，报 `Permission denied`。务必先 `adb shell ls -la` 确认备份文件确实存在且大小正常，再执行 `adb uninstall`！

## 5. 其他实操小坑

### 本地检查 Kotlin 语法而不编译项目
- 本机没有独立的 `kotlinc` / Kotlin compiler embeddable，不要尝试本地 Gradle。
- 可下载独立 ktlint CLI（`ktlint-1.7.1/bin/ktlint` 是 shell 脚本头 + fat jar 的自执行包，复制为 `.jar` 后即可用 `java -jar ktlint.jar <files>` 运行），能检查 Kotlin 语法错误和 ktlint 规则。新报错注意与 HEAD 基线对比，避免误改原有代码风格。

### GitHub artifact 下载慢
- 使用 `aria2c` 下载 GitHub Actions 产物。通过 GitHub API 获取产物下载重定向地址，使用 `aria2c --continue=true` 支持续传。临时下载地址过期时重新获取。

### 修改 `applicationId` 为 `com.wzk.translator`
- 只改 `app/build.gradle.kts` 中的 `applicationId`，保持 `namespace = "dev.davidv.translator"` 不变（避免改 `R` 引用和大量 import）。
- FileProvider 的 authorities 在 Manifest 中使用 `${applicationId}.fileprovider`，代码中使用 `"${context.packageName}.fileprovider"`，均会自动跟随新包名。
- `TapToTranslateNotification.ACTION_OPEN_POPUP` 只是字符串 Action 常量，Intent 显式指定了 `ProcessTextActivity::class.java`，不受包名变更影响。
- Manifest 中的 `dev.davidv.translator.ITranslationService` 是跨应用公开协议 Action，保持原值以便外部 ROM 服务能找到。
- 改包名后是全新应用，可与原 `dev.davidv.translator` 共存；数据目录独立，首次需重新下载语言包。

### 首次语言下载页四周黑边闪 + 双顶栏（真机 ColorOS 等 ROM）
- **原因 1**：`themes.xml` 在 framework 父主题 `android:Theme.Material.Light.NoActionBar` 下写了 `android:windowBackground = ?attr/colorSurface`，该属性在此主题未定义，解析为黑/透明；同时 `TranslatorTheme` 没有包 `Surface` 背景。`enableEdgeToEdge()` 下未被 Compose 背景覆盖的区域直接露出黑色窗口底色。
- **原因 2**：`no_languages` 路由外层用裸 `Column`（带 `horizontal = 12.dp` 和 `navigationBarsPadding()`）包裹内层带 `TopAppBar`（“语言设置”）的 `NoLanguagesScreen` `Scaffold`。四周透明边露出黑底，滑动过度回弹时视觉黑底闪烁；同时外层“翻译”顶栏 + 内层“语言设置”顶栏叠成两层。
- **修复**：`TranslatorTheme` 内包一层全屏 `Surface(color = surface)`；`windowBackground` 改为 `@color/window_background`（含 `values-night`）；`no_languages` 与 `NoLanguagesScreen` 统一使用单个全屏 `Scaffold`（`containerColor = surfaceContainer`，与 `MainScreen` 一致），顶栏只保留一行 `ConversationTopBar`，底部 `LanguageSetupDoneBar` 自带 `navigationBarsPadding`。

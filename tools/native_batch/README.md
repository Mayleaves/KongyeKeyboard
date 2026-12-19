# 原生批量拼音解码实验

4.2.16 开始，普通构建打包此插件，通过运行库及插件 SHA256 和接口版本核验后启用。查询候选时仅为完整标准全拼或其中可独立输入的完整前缀批量追加字母。4.3.19 另支持下述点选恢复场景。`-PnativeBatch=false` 可构建无插件的回退包。`-PnativeBatchLab=true` 构建独立 `com.kongye.keyboard.batchlab` 实验应用，不能作为正式更新发布。

## 方案与限制

逐字回放会让 libime 对积压输入重复解码。本插件使用匹配版本的 `PinyinState` 定义和 `PinyinContext.type(string_view)` 一次追加多个字母，再发送 End 事件，让原拼音引擎生成自己的 preedit 和候选。上游 `sendKeyToFcitxString` 表示一个键符号，不是批量文本接口。

仅处理普通全拼模式、未选词、光标位于末尾、原生 raw 与调用方完全一致的状态。常规查询目标串须能由原标准音节表完整切分，新增部分必须为至少两个 a-z 字母，总长不超过 128。合法纠错变体可复用加速。追加异常会要求调用方清空并回放。所有调用留在原生 owner thread，取消后在调用边界检查版本。原生调用本身不能中途打断。

4.3.19 快点当前首项并取消仍在运行的纠错时，可以从空状态恢复已经展示过的混拼。限定普通原生候选完整覆盖它自己的 5～16 个小写字母，3～5 个标准音节中仅中间一处缩为首字母，末音节允许未打完。排除 i/u/v 起始、显式隔音、纠错、模糊、简拼标记和学习写入。原生预编辑串不符、候选缺失或实际消费较短时按原路径复查。候选来源之外的余键不参与恢复。此例外只在选词时使用，不影响候选查询。

插件依赖精确的 C++ 私有类布局，**不能跨 Fcitx/libime/AAR 版本复用**。`runtime-pins.json` 固定实际运行库摘要，测试启动及构建均验证。没有替换原 AAR，也没有第二套 C++ runtime；采用相同 NDK、Boost 与源码版本，链接已有 `libfcx_shared.so`。支持 arm64-v8a、x86_64。GPL-3.0-only 桥接源码见 bridge.cpp；上游源代码和许可证分别随固定来源提供。

4.3.20 首批候选查询时，若整串不能批量追加，且至少积压 3 个字符，尝试首个显式隔音符之前的完整拼音。没有隔音符时只尝试去掉末字母的前缀。前缀仍须符合完整音节检查，且至少能追加两个字母。其余字符按原顺序逐键回放。未改纠错变体、扩展页和点选恢复的调用条件。

独立引擎的 `primary-prefix` 在同包内交替开关前缀优化，验证首批和最终候选的一致性。真机需私有检查点和授权，不能用该计时推算触屏或绘制延迟。

## 准备和构建

Python 3.11+；NDK 下载约 749 MB，首次准备会校验固定 SHA256。已有匹配的下载和工具链可复用。

```powershell
python -X utf8 tools/native_batch/prepare.py
python -X utf8 tools/native_batch/build.py --ndk "E:/Vibe Coding/Android/Toolchains/android-ndk-r28"
```

固定来源：Fcitx5 `16465b04f675105da9fde14e7087984bdc07a146`、libime `7b638a433815ed7a29d9bcb8d59aed7366bd3b28`、chinese-addons `9614900b591d180315144b14c529be756fa0e4da`、Boost 1.86.0、NDK 28.0.13004108。脚本内含来源地址和摘要。原有 `app/libs/fcitx5-0.1.3.aar` 与工程其他离线依赖仍按项目原流程准备。

从 `E:/Vibe Coding/Android/Open Android Build Shell.cmd` 进入项目，运行：

```bat
gradlew.bat -PnativeBatchLab=true :app:assembleRelease :app:assembleReleaseAndroidTest --offline --console=plain --max-workers=1
```

签名沿用本机原有配置；命令行注入签名时不要把密码写入版本库。生成文件都在 build 目录。Gradle preBuild 会调用构建脚本；普通构建把两个 ABI 的插件放入生成的 jniLibs，并打包指纹清单。实验构建仅在测试资产中放插件，不通过正常安装目录自动启用。可用 `-PnativeBatchNdk=<路径>`、`-PpythonExecutable=<解释器>` 指定工具链；首次须先运行 prepare.py，离线 Gradle 构建不自行下载。

## 测试

先通过 `adb devices` 确认目标；复用已有模拟器。真机必须先取得用户明确授权。

```powershell
python -X utf8 tools/native_batch/run.py --serial emulator-5554 --install
python -X utf8 tools/native_batch/run.py --serial HQ629V0361 --install --physical-authorized
python -X utf8 tools/native_batch/run.py --serial HQ629V0361 --physical-authorized --ui
python -X utf8 tools/native_batch/run.py --serial 77079774 --physical-authorized --install --matrix
```

UI/矩阵模式暂时切换到实验 IME，在独立合成测试框执行四轮正反顺序快打，结束恢复原默认输入法及实验 IME 启用状态。不操作私人应用，不读取系统剪贴板。用户学习、打字统计在快打期间关闭，结束核对偏好和个人词文件摘要。矩阵模式额外分别在旧/新路径执行 216 项纠错和 144 项模糊音规则检查，共 720 项，保留候选尾部排序评审，不把规则门禁冒充完整排序一致性证明。脚本与每日测试共用锁，拒绝并发设备测试。

正式安装包使用 `tools/pinyin41/run_daily.py --serial <设备> --install --phone-ui --require-native-batch --splits validation --modes bundled-batch phone-fast-typing-warm sms-priority startup-commit abbreviation-selection`，要求实际加速计数命中，并在同一正式包内关闭/开启两轮正反顺序对照。缺少指纹或接口核验失败时不启用插件，仍使用旧解码。

引擎门禁：32 组新建/增量拼写对照、26 组错拼/简拼/隔音符/ü/特殊起始字母对照，比较完整候选页的顺序及元数据；另有 4 组整句/部分选词消耗长度对照和取消恢复。UI 门禁另有 4×216 个合成字母，验证不丢字、最终候选稳定与两模式首选一致，并检查原生计数器证明确实启用。计时使用最后 UP 到绘制开始，不等同于屏幕像素出现或真人输入延迟。

每次结果写入 `build/pinyin41/<日期>/<时间>-batch-*/`，保留失败和清理记录。不要把单次、新建引擎与预热 UI 的耗时混为同一指标。已有实验记录见 [测试报告](../../docs/testing/原生批量解码-实验验证.md)。

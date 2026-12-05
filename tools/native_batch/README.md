# 原生批量拼音解码实验

此分支仅用于验证方案，普通构建仍为 4.2.14，默认关闭批量路径。实验应用包名 `com.kongye.keyboard.batchlab`，与正式版并存；插件只接受该包的 input context。不要将实验 APK 作为正式更新发布。

## 方案与限制

逐字回放会让 libime 对积压输入重复解码。本插件使用匹配版本的 `PinyinState` 定义和 `PinyinContext.type(string_view)` 一次追加多个字母，再发送 End 事件，让原拼音引擎生成自己的 preedit 和候选。上游 `sendKeyToFcitxString` 表示一个键符号，不是批量文本接口。

仅处理普通全拼模式、未选词、光标位于末尾、原生 raw 与调用方完全一致的状态。新增部分必须为至少两个 a-z 字母，总长不超过 128；空串起始 i/u/v、含隔音符等不支持情况走原逐键路径。追加异常会要求调用方清空并回放。所有调用留在原生 owner thread；取消后在调用边界检查版本。原生调用本身不能中途打断。

插件依赖精确的 C++ 私有类布局，**不能跨 Fcitx/libime/AAR 版本复用**。`runtime-pins.json` 固定实际运行库摘要，测试启动及构建均验证。没有替换原 AAR，也没有第二套 C++ runtime；采用相同 NDK、Boost 与源码版本，链接已有 `libfcx_shared.so`。支持 arm64-v8a、x86_64。GPL-3.0-only 桥接源码见 bridge.cpp；上游源代码和许可证分别随固定来源提供。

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

签名沿用本机原有配置；命令行注入签名时不要把密码写入版本库。生成的插件、实验 manifest、资产都在 build 目录。常规构建去掉 `-PnativeBatchLab=true`，不会打包插件资产。

## 测试

先通过 `adb devices` 确认目标；复用已有模拟器。真机必须先取得用户明确授权。

```powershell
python -X utf8 tools/native_batch/run.py --serial emulator-5554 --install
python -X utf8 tools/native_batch/run.py --serial HQ629V0361 --install --physical-authorized
python -X utf8 tools/native_batch/run.py --serial HQ629V0361 --physical-authorized --ui
```

最后一条暂时切换到实验 IME，在独立合成测试框执行四轮正反顺序快打，结束恢复原默认输入法及实验 IME 启用状态。不操作私人应用，不读取系统剪贴板。用户学习、打字统计在快打期间关闭，结束核对偏好和个人词文件摘要。引擎测试不切换输入法，不写入学习数据。脚本与每日测试共用锁，拒绝并发设备测试。

引擎门禁：32 组新建/增量拼写对照、26 组错拼/简拼/隔音符/ü/特殊起始字母对照，比较完整候选页的顺序及元数据；另有 4 组整句/部分选词消耗长度对照和取消恢复。UI 门禁另有 4×216 个合成字母，验证不丢字、最终候选稳定与两模式首选一致，并检查原生计数器证明确实启用。计时使用最后 UP 到绘制开始，不等同于屏幕像素出现或真人输入延迟。

每次结果写入 `build/pinyin41/<日期>/<时间>-batch-*/`，保留失败和清理记录。不要把单次、新建引擎与预热 UI 的耗时混为同一指标。已有实验记录见 [测试报告](../../docs/testing/原生批量解码-实验验证.md)。

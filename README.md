# Nrfr Root

面向 KernelSU 与 APatch 的 SIM 显示配置模块。项目只包含可刷入模块、模块 WebUI 和原始 DEX 命令后端，不包含 Android App 或 APK。

## 功能

- 读取活动 SIM 与当前 `CarrierConfig` 覆盖状态
- 按 SIM 卡槽分别设置国家码和运营商名称
- 以 root 身份调用 `ICarrierConfigLoader.overrideConfig(...)`
- 将期望配置保存在 `/data/adb/nrfr/config.properties`
- 开机完成或 SIM/订阅映射变化后自动重放
- 提供 KernelSU/APatch 模块 WebUI
- 支持逐卡还原；卸载时尝试清除活动卡槽的覆盖

模块只覆盖 Android 电话框架返回的数据，不会修改实体 SIM/eSIM、IMSI、ICCID、MCC/MNC、号码或实际注册的运营商网络。

## 运行结构

```text
KernelSU / APatch WebUI
        │ root exec
        ▼
     nrfrctl
        │ app_process + CLASSPATH
        ▼
     nrfr.dex
        │ Binder, UID 0
        ▼
ICarrierConfigLoader.overrideConfig(..., persistent=true)
```

模块不写入 `/system`，所有运行配置和日志位于 `/data/adb/nrfr/`。

## 安装和使用

要求：

- Android 11 / API 30 或更新版本
- KernelSU 或 APatch
- 支持模块 WebUI 的管理器版本

步骤：

1. 在模块管理器中安装 `Nrfr-Module-v*.zip`。
2. 重启手机。
3. 打开模块 WebUI。
4. 为每张 SIM 配置国家码和运营商名称，然后点击“保存并生效”。
5. 需要恢复时点击“还原默认”。

运行日志位于 `/data/adb/nrfr/service.log`。

## 从源码构建

需要 JDK 17 或 21，以及包含 Android API 34 以上平台和 D8 的 Android SDK。生成的后端最低支持 Android 11 / API 30：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat assembleModule
```

产物：

```text
build/outputs/module/Nrfr-Module-v0.4.8.zip
```

只生成原始 DEX 后端：

```powershell
.\gradlew.bat :backend:dex
```

## 验证边界

- 构建会验证 Java 编译、DEX 生成和模块 ZIP 打包。
- Android 11 至 Android 13 的兼容路径基于对应 AOSP 接口实现，仍需在各版本真机上验证。
- 仍需在真实 KernelSU/APatch 设备上验证 Binder、SELinux、厂商差异及双卡热插拔行为。
- 部分厂商可能改变隐藏接口签名或限制 root 调用；后台错误会记录在 `service.log` 中。

## 许可证

本项目使用 Apache-2.0 许可证，完整文本见 `LICENSE`。

## 免责声明

修改运营商配置可能影响系统显示、漫游判断、区域识别或依赖电话框架的应用行为。请确保设备具备可恢复的 root 环境，并自行承担使用风险。

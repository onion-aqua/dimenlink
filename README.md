# 次元通信 · DimenLink

次元通信的 Android 客户端与 Unity 演出层。精简版可独立安装，使用原生聊天、设置和角色卡界面。要在地图中进入 3D 场景，需在本地配置自己的模型、材质、动作和场景数据。[下载 0.1 β 精简版 APK](https://github.com/onion-aqua/dimenlink/releases/download/v0.1-beta/dimenlink-minimal-0.1-beta.apk) · [资源配置与场景示例](docs/资源配置.md)

## 构建 Android 客户端

安装 JDK 17 和 Android SDK Platform 35。用 Android Studio 打开仓库根目录，或设置 `ANDROID_HOME` 后运行 Gradle Wrapper。

```powershell
.\gradlew.bat :android-host:assembleDebug
```

macOS 和 Linux 使用 `./gradlew :android-host:assembleDebug`。生成的 APK 位于 `android-host/build/outputs/apk/debug/android-host-debug.apk`，最低系统为 Android 8.0。调试包名为 `com.dimenlink.agent.minimal`，可与完整版并存。首次运行后，可在应用设置中配置自己的模型服务。

## 使用自有内容

将 Android 使用的目录和预览图放在本地内容目录的 `assets/` 中。接入 Unity 演出时，用 Unity 6000.3.28f1 打开 `Unity/`，安装 Android Build Support，按资源文档准备角色、场景及绑定，再导出 Android 工程。将本地内容和导出目录传给 Gradle。

```powershell
.\gradlew.bat :android-host:assembleDebug -PcontentDir=local-content -PunityExport=unity-export
```

Android 宿主和 Unity 通过同一次导出的注册表匹配地点、角色和动作。文档给出了从一个虚构工作室模型到可进入地图地点的完整路径，以及光照、反射、色温、距离雾和碰撞范围的配置位置。[资源配置](docs/资源配置.md)

项目许可见 [LICENSE](LICENSE)。第三方组件的许可随对应源码或依赖分发。

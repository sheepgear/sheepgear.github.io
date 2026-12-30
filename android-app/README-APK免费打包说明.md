# SHEEPGEAR 安卓原生 `.apk` 免费云端打包说明（0 元 · 免装 Android Studio）

本目录 `android-app/` 是为 SHEEPGEAR 定制的**轻量级安卓原生工程**（仅约 2.8 MB），由 GitHub Actions 云端免费编译签名生成 `SHEEPGEAR.apk`。

## 相比普通网页版的 4 项原生增强
1. **本地 HTTPS 安全域离线秒开**：基于 Google 官方 `WebViewAssetLoader`（`https://appassets.androidplatform.net`），无需联网即可秒开，永久保留 IndexedDB 装备方案与离线等高线瓦片，且原生支持导入和风 Ed25519 私钥。
2. **直读手机物理气压计传感器（`Sensor.TYPE_PRESSURE`）**：打开「海拔实时高度」时自动读取手机硬件大气压（hPa），校准后激活 0.1 米级气压测高融合，树林/峡谷遮挡不乱跳。
3. **直读 GNSS 芯片原生垂直精度与卫星数**：通过 Android `Location.getVerticalAccuracyMeters()` 直接向页面传递卫星垂直精度，彻底解决部分浏览器内核返回「精度未提供」的问题。
4. **原生文件导入与保存**：支持导入 GPX/KML 路线、JSON 装备备份，导出的 GPX 实测轨迹、PNG 分享卡、留守安全报备单直接存入手机 `Download` 目录。

---

## 如何免费获取 `SHEEPGEAR.apk`（全自动）

1. **同步并推送到 GitHub**（按你日常更新网页的方式，运行 `更新网页-新GitHub.bat` 或手动上传 `deploy-github/`）：
   - `prepare-deploy-github.ps1` 与 `update-sheepgear.ps1` 已自动包含 `android-app/` 与 `.github/workflows/build-android-apk.yml`。
2. **首次触发云端编译**：
   - 打开仓库页面：`https://github.com/sheepgear/sheepgear.github.io/actions`
   - 如果使用网页上传或个人账号推送，Actions 会**自动开始打包**；
   - 如果使用 SSH Deploy Key 推送（GitHub 默认对 Deploy Key 不自动触发首次 Action），只需在 `Actions` 页面点左侧 **「Build Android APK」** → 右侧点 **「Run workflow」** 即可一键免费编译（约 60 秒完成）。
3. **下载安装**：
   - 编译完成后，APK 会自动发布到：`https://github.com/sheepgear/sheepgear.github.io/releases/latest/download/SHEEPGEAR.apk`
   - 在 SHEEPGEAR 网页点击顶栏 **「📲 安装 App」** 即可一键直接下载安装！

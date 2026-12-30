# SHEEPGEAR 安卓原生 `.apk` 免费云端打包与无线自动热更新说明

本目录 `android-app/` 是为 SHEEPGEAR 定制的**轻量级安卓原生工程**（安装包仅约 2.8 MB），由 GitHub Actions 云端免费编译签名生成 `SHEEPGEAR.apk`，并内置 **OTA 无线自动热更新引擎**。

## 5 项核心原生能力
1. **装一次终身自动热更新（OTA + SHA-256 防劫持校验）**：
   - **没网进山时**：0 秒直接加载本机内置/上次同步好的单文件，100% 纯离线秒开；
   - **有网打开时**：后台仅消耗 **~160 字节** 读取 `https://sheepgear.github.io/version.json` 比对构建哈希；一旦发现你更新了网页，自动在后台流式下载最新单文件并通过 **SHA-256 完整性校验**（防止酒店/机场认证 Wi-Fi 劫持页面污染本地离线库），原子替换至同源安全域 `https://appassets.androidplatform.net/index.html`——**用户装备方案、校准偏移、和风私钥、已缓存离线地图瓦片 100% 保留，无需重新下载安装 APK**！
2. **本地 HTTPS 安全域离线秒开**：基于 Google 官方 `WebViewAssetLoader`，永久保留 IndexedDB 与 CacheStorage，支持导入和风 Ed25519 私钥。
3. **直读手机物理气压计传感器（`Sensor.TYPE_PRESSURE`）**：打开「海拔实时高度」自动推送硬件大气压（hPa），校准后激活 0.1 米级气压测高融合。
4. **直读 GNSS 芯片原生垂直精度与卫星数**：直接传递 `Location.getVerticalAccuracyMeters()`，消除部分浏览器内核返回「精度未提供」的问题。
5. **原生文件导入与直存 `Download` 目录**：支持导入 GPX/KML 路线与 JSON 装备备份，导出的 GPX 轨迹、PNG 分享卡、留守安全报备单直接落盘到手机 `Download` 目录。

---

## 如何免费获取 `SHEEPGEAR.apk`（只需首次编译一次，后续全自动热更新）

1. **同步并推送到 GitHub**（按你日常更新网页的方式，运行 `更新网页-新GitHub.bat` 或手动上传 `deploy-github/`）。
2. **首次触发云端编译**：
   - 打开仓库页面：`https://github.com/sheepgear/sheepgear.github.io/actions`
   - 点击左侧 **「Build Android APK」** → 右侧点击 **「Run workflow」**（约 60 秒自动编译发布完成）。
3. **下载安装一次即可**：
   - 在 SHEEPGEAR 网页点顶栏 **「📲 安装 App → ⬇ 下载安卓 SHEEPGEAR.apk」** 安装到手机；
   - **以后日常改网页功能/装备库/天气算法**：只需照常推送更新网页，所有已安装 APK 的手机联网打开即自动静默热更新！

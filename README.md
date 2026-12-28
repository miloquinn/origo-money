# 记元 Android

Jetpack Compose 客户端，支持 Android 8 及以上。需要 JDK 21、Android SDK 36，使用项目自带的 Gradle Wrapper。设置 ANDROID_HOME 或本地 local.properties。

```sh
./gradlew --max-workers=2 :app:testDebugUnitTest :app:assembleDebug
```

Debug 默认使用模拟器宿主机的演示账本 `http://10.0.2.2:4297/api`。在[服务端](https://github.com/miloquinn/origo-money)运行 `.venv/bin/python preview.py`。可用 `-PmoneyApi=http://10.0.2.2:4296/api` 改为宿主机 Docker，测试请使用隔离的数据库。Release 默认使用官方站，不含签名材料。

## 自建

先保存草稿并退出登录，点登录页底部「更换 → 自建」，输入 HTTPS 根地址，用该实例的本地账号登录。切换后不会迁移流水。凭据、安装标识和模型配置按站点隔离。

「对话」顶部可选手机识图或自定义模型。识图向当前账本服务提交文字，自定义模型使用自己的 Key 直连兼容的 HTTPS API，包含近期对话和所选图片。仅官方元知账号可用元知 AI。

`Api.kt` 负责网络和凭据，`MoneyModel.kt` 管理会话与切站，`Integration.kt` 管理模型配置、识图和发送。Mochi Compose 的许可见 `app/src/main/assets/licenses/`。

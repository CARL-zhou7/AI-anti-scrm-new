# V3 部署说明

本页仅记录 V3 的构建与发布流程，不部署 V4，不记录真实服务器地址、账号、密码、密钥或微信 AppID。

## 网页端与后端

1. 本地准备 JDK 21、Maven 和 Node.js，在仓库根目录安装前端锁文件中的依赖：`npm --prefix frontend ci`。先运行 `npm --prefix frontend test`（或仓库定义的等效测试命令）。
2. 从仓库根目录运行以下命令。请在本地设置好 `JAVA_HOME`，并确保 `mvn.cmd` 在 PATH：

   ```powershell
   $maven = (Get-Command mvn.cmd -ErrorAction Stop).Source
   .\deploy\build-deploy.ps1 -Target web -JavaHome $env:JAVA_HOME -Maven $maven
   ```

3. 输出是本地的 `deploy/out/app.jar`。脚本会重建用于打包的 `.tools/pkg/backend`，不要把素材或唯一副本放在那里。JAR 不进源码仓库。
4. 在发布前，按 [环境变量样例](prod/env.example) 与 [生产配置模板](prod/application-prod.yml) 准备目标环境变量，从部署环境的安全配置注入凭据。先确认目标数据库与备份，再由 Flyway 校验并执行迁移；不要手工改表或修改已执行的迁移。
5. 发布时留好上一版 JAR，使用已配置的 [systemd 服务](prod/anti-scam.service) 或现有启停脚本，二选一。需要独立提供静态网页时，可按 [Nginx 模板](nginx/anti-scam-web.conf) 配置。仓库中的部署模板保留历史环境路径，使用前应换成目标环境的路径与端口。
6. 验收先看服务与迁移日志，再检查网页首页和登录、关键业务，以及刷新子路由能否打开。仅在数据库向后兼容时回退应用包，不能把替换 JAR 当成数据库回滚。

## 微信小程序与 H5

- 小程序源码在 `mini_program` 分支，不从 `main` 构建。在该分支下进入 `miniprogram` 运行 `npm ci`、`npm test`、`npm run build:mp-weixin`，把生成产物导入微信开发者工具。AppID 和已备案的 HTTPS 请求域名在各自环境中配置，不进入仓库。
- H5 与微信小程序是不同产物。如果要把小程序 H5 打进后端 JAR，打包环境必须同时有 V3 打包脚本和小程序源码，再以 `-Target h5` 构建；不要因此把小程序源码或 ZIP 并入 `main`。

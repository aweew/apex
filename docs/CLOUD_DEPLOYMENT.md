# Apex 云服务器 Docker 部署

本文用于把 Apex 部署到普通 Linux 云服务器。MySQL、Redis、后端和前端由
`docker-compose.cloud.yml` 放在同一套编排里。不要使用 NAS 那份
`docker-compose.prod.yml`：它要求宿主机上已经存在外部 MySQL 网络。

## 1. 端口和目录

- 建议项目目录：`/opt/apex`。
- 默认入口：`http://<服务器公网地址>:8088/`。
- 安全组只放行 TCP `8088`。不要放行 `3306`、`6379` 或 `8080`。
- MySQL 和 Redis 只在 Docker 网络内监听，编排不会把这两个端口发布到宿主机。

如果前面已经有本机 Nginx 或 Caddy，把 `.env.cloud` 中的 `APEX_HTTP_BIND` 改成
`127.0.0.1`，再由外层代理转发到该端口。域名和 HTTPS 放在这层代理上，不要改前端
容器里的 Nginx 来替代。

## 2. 准备服务器

安装 Git、Docker Engine 和 Docker Compose v2。当前用户需要能访问 Docker
daemon。私有仓库使用只读 Deploy Key，不要把个人电脑的私钥复制到服务器。

```bash
sudo mkdir -p /opt/apex
sudo chown "$USER" /opt/apex
git clone git@github.com:aweew/apex.git /opt/apex
cd /opt/apex
git checkout deploy/cloud-server
cp .env.cloud.example .env.cloud
chmod 600 .env.cloud
```

编辑 `.env.cloud`，至少替换以下字段：

```dotenv
MYSQL_HOST=mysql
MYSQL_ROOT_PASSWORD=数据库 root 强密码
MYSQL_USER=apex_app
MYSQL_PASSWORD=应用数据库强密码
REDIS_PASSWORD=Redis强密码
APEX_JWT_SECRET=至少32位随机字符串
```

`MYSQL_HOST` 必须保持 `mysql`，这是编排内 MySQL 服务名。应用使用
`MYSQL_USER`，不要把 root 密码配给后端。

可使用下面的命令生成 JWT 密钥：

```bash
openssl rand -hex 32
```

如需 AI 摘要，再设置 `APEX_AI_ENABLED=true` 和 `APEX_AI_API_KEY`。真实的
`.env.cloud` 已被 Git 忽略，也不会被复制进镜像。

生产默认关闭 Swagger。如需临时开放文档，设置 `APEX_API_DOCS_ENABLED=true`。
前端和 API 同源，一般不用改 `APEX_CORS_ALLOWED_ORIGIN_PATTERNS`。

## 3. 构建和启动

部署脚本只读取已有的 `.env.cloud`，不会从模板复制，也不会创建或覆盖生产配置。

```bash
sh scripts/deploy-cloud.sh
```

默认会先执行 `git pull --ff-only`，再构建、启动并验证服务。首次部署会创建空的
`apex` 数据库。后端 Flyway 在空库上执行 `V44` 及之后的迁移来建表，不要把
`docs/sql` 挂进 MySQL 初始化目录。

按服务部署：

```bash
sh scripts/deploy-cloud.sh --be  # 先确保 MySQL 与 Redis 运行，再部署后端
sh scripts/deploy-cloud.sh --fe  # 只部署前端
```

使用 root 在仓库中执行一次，可安装全局命令：

```bash
sh scripts/deploy-cloud.sh --install-command
deploy-cloud.sh
```

只检查配置，不启动容器：

```bash
sh scripts/deploy-cloud.sh --check
```

首次构建会下载 Maven、npm、Java 和 Python 依赖。后端构建使用 BuildKit 缓存
Maven 本地仓库，日常部署不要清理这个缓存。2 GB 内存的机器可以把
`JAVA_TOOL_OPTIONS` 调成 `-Xms128m -Xmx512m`。

## 4. 验证

```bash
docker compose --env-file .env.cloud -f docker-compose.cloud.yml ps
curl --fail http://127.0.0.1:8088/apex/api/health
```

健康接口返回成功后，用服务器地址打开 `http://<服务器公网地址>:8088/`。浏览器
只访问前端端口，由容器内 Nginx 把 `/apex` 转发给后端。

## 5. 备份和日常操作

升级前备份数据库。下面的命令在服务器上执行，密码从 `.env.cloud` 读取，不要把
密码写进 shell 历史之外的仓库文件：

```bash
set -a
. ./.env.cloud
set +a
docker exec apex-mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
  --single-transaction --routines --databases "$MYSQL_DATABASE" \
  > "apex-$(date +%Y%m%d%H%M%S).sql"
```

拉取代码并升级：

```bash
sh scripts/deploy-cloud.sh
```

停止并保留数据卷：

```bash
docker compose --env-file .env.cloud -f docker-compose.cloud.yml down
```

不要添加 `-v`。`-v` 会删除 MySQL、Redis、输出和日志卷。

## 6. 常见问题

### 安全组放行了 3306

编排没有发布 `3306` 和 `6379`。如果安全组仍放行这两个端口，关闭它们。数据库
恢复和排障使用 `docker exec`，不需要宿主机端口。

### 后端一直 unhealthy

先看后端和 MySQL 日志：

```bash
docker compose --env-file .env.cloud -f docker-compose.cloud.yml logs --tail=120 backend mysql
```

确认 `MYSQL_HOST=mysql`，并且 `MYSQL_PASSWORD` 与 MySQL 容器创建时的应用账号
密码一致。数据卷已经初始化后，只改 `.env.cloud` 不会改变已有 MySQL 账号密码。

### 页面能打开但接口返回 502

确认 `backend` 为 healthy。生产环境的前端 API 地址固定为 `/apex`，不要改成
服务器的 `8080`。

## 7. 复用服务器 infra 编排

服务器已运行 `infra` 编排（`infra-mysql`、`infra-redis`、`infra-nginx`，共享网络
`infra_shared`）时，使用 `docker-compose.infra.yml`，只启动 Apex 后端和前端。
在 `.env.cloud` 中设置：

```dotenv
APEX_STACK=infra
INFRA_DOCKER_NETWORK=infra_shared
MYSQL_HOST=mysql
MYSQL_USER=apex_app
MYSQL_PASSWORD=apex_app 账号密码
REDIS_PASSWORD=infra-redis 的密码
REDIS_DATABASE=4
APEX_CORS_ALLOWED_ORIGIN_PATTERNS=https://apex.aweew.com
```

`apex` 库和 `apex_app` 账号需要在 `infra-mysql` 中预先创建，账号只授权 `apex.*`。
前端容器 `apex-fe` 不发布宿主机端口，由 `infra/nginx/conf.d/apex.conf` 按容器名转发。
部署脚本在该模式下不要求 `MYSQL_ROOT_PASSWORD`，部署后在前端容器内验证
`/apex/api/health`。

# 个人知识库后端

使用 Java 21、Spring Boot 3.5.16 和 MySQL 8.4 LTS。接口前缀为 /api/v1，完整契约见 [OpenAPI 3.1](openapi.yaml)。

## 本地启动

先将 Java 21 加入 PATH，或设置 JAVA_HOME。创建使用 utf8mb4 的 MySQL 数据库，例如使用 CREATE DATABASE knowledge_base CHARACTER SET utf8mb4。Flyway 会在空库创建 InnoDB 表。首次启动时应用从环境变量读取初始账号，把密码以 BCrypt 哈希保存。初始化成功后可从环境中移除初始凭据。密码最多 72 个 UTF-8 字节。

Windows PowerShell 示例。使用能够访问目标库的 MySQL 账号，首次启动另外设置网站登录账号。

~~~powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:mysql://39.106.151.177:3306/knowledge_base'
$env:SPRING_DATASOURCE_USERNAME = Read-Host 'MySQL 用户名'
$dbPassword = Read-Host 'MySQL 密码' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $dbPassword).Password
$env:KB_INITIAL_USERNAME = 'owner'
$initialPassword = Read-Host '知识库 owner 的初始密码' -AsSecureString
$env:KB_INITIAL_PASSWORD = [System.Net.NetworkCredential]::new('', $initialPassword).Password
.\mvnw.cmd spring-boot:run
~~~

macOS 或 Linux 配置同名环境变量后运行 ./mvnw spring-boot:run。API 默认监听 8080，健康检查默认在环回地址的 8081 端口提供，路径为 /actuator/health。

从项目根目录启动时，也可在本地 `.env` 文件中设置 `spring.datasource.password`。该文件由 Git 忽略，运行配置中的 `SPRING_DATASOURCE_PASSWORD` 优先于文件中的值。

PowerShell 设置的环境变量作用于该窗口及其启动的子进程。通过 IntelliJ IDEA 的运行按钮启动时，在 Maven 运行配置的「修改选项 → 环境变量」里单独设置上述变量，项目目录设为本目录，JRE 选 Java 21，命令行填入 spring-boot:run。项目也将 spring-boot:run 设为 Maven 默认目标。若启动日志显示 Communications link failure，先确认 MySQL 服务在 JDBC 地址监听，再检查库名和凭据。

MySQL 错误 1045 且日志包含 using password: NO 时，启动进程没有收到数据库密码。在同一个 PowerShell 窗口设置 SPRING_DATASOURCE_USERNAME 和 SPRING_DATASOURCE_PASSWORD，再执行 Maven 命令。若目标库尚未创建，先用有建库权限的 MySQL 账号执行 CREATE DATABASE IF NOT EXISTS knowledge_base CHARACTER SET utf8mb4。

前端开发服务器可以将 /api 代理到 http://localhost:8080。登录前先请求 GET /api/v1/auth/csrf，将返回的令牌通过指定请求头随表单登录请求发送。登录成功后重新获取令牌，后续写请求使用新令牌和会话 Cookie。

## 构建与测试

使用 .\mvnw.cmd install 或 ./mvnw install 构建并安装到本地 Maven 仓库。常规构建运行单元测试，无需启动 Docker 或 MySQL。

使用 .\mvnw.cmd -Pintegration-tests verify 或 ./mvnw -Pintegration-tests verify 运行 MySQL 集成测试。该 profile 使用 Testcontainers 启动 MySQL 8.4。也可以设置 KB_TEST_DB_URL、KB_TEST_DB_USERNAME 和 KB_TEST_DB_PASSWORD 指向独立的 MySQL 测试实例。设置 KB_TEST_DB_URL 会自动启用集成测试。测试账号需要创建和删除临时数据库的权限，测试会在随机命名的库中执行迁移并在结束后清理该库。

构建产物为 target/knowledge-base-0.1.0-SNAPSHOT.jar。测试覆盖会话和 CSRF、目录约束、Markdown 导入、大于 64 KiB 的正文、UTC 时间、发布并发冲突、失败回滚、历史恢复和字面搜索。

## 部署与恢复

使用 --spring.profiles.active=prod 启用 Secure Cookie 和反向代理协议头。部署时将应用端口限制在可信网络内。替换域名、证书和静态文件根路径，保留 /api/ 路径以及 SPA 路由回退规则。健康检查端口单独提供给运维。[Nginx 示例配置](deploy/nginx.conf)

生产环境可通过 SPRING_FLYWAY_USER 和 SPRING_FLYWAY_PASSWORD 为 Flyway 配置有 DDL 权限的独立账号，应用账号使用业务所需的读写权限。连接池以 UTC 设置应用的 MySQL 会话。部署时确认 max_allowed_packet 可容纳正文和搜索投影，设置为 4 MiB 或更高。

升级时，Flyway V4 会从仍保留的所有发布版本回填发布统计。升级前已永久删除且数据库中没有版本记录的发布历史无法回填。升级后，新版本与发布统计在同一事务写入，删除文档会保留发布统计记录。

上线前按项目约定确认 Spring Boot 3.5 系列的后续安全维护安排。应用日志记录请求 ID、路径模板、HTTP 状态和耗时，生产环境避免开启会记录业务 SQL 参数的日志。

MySQL 备份包含账号、目录、草稿、历史快照、发布统计记录、搜索投影和 Flyway 历史。使用 mysqldump --single-transaction --no-tablespaces --set-gtid-purged=OFF 生成逻辑备份，在独立实例中通过 mysql 客户端恢复到空数据库。将测试应用连接到恢复后的库，检查迁移和健康状态，再验证登录、阅读、历史、草稿和搜索。

从旧版 PostgreSQL 切换时，需要在独立的 MySQL 库初始化结构并另行迁移账号、目录、草稿和发布快照，保留 UUID、时间和版本关系。搜索投影可从迁移后的快照重新生成。

需要从当前发布版本重建搜索投影时，使用 --kb.search.rebuild-on-startup=true 启动一次。重建使用一个事务，执行期间读取仍可继续，涉及文档表的写操作会等待事务结束。

`$env:SPRING_DATASOURCE_USERNAME = Read-Host 'root'
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'bhbbhb' -AsSecureString)).Password

$env:KB_INITIAL_USERNAME = 'owner'
$env:KB_INITIAL_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'bhbbhb' -AsSecureString)).Password

.\mvnw.cmd spring-boot:run`

# config/

本地开发用的密钥配置放这里，**不要放进 `src/main/resources/`**。

## 为什么

Maven 会把 `src/main/resources/` 下的所有文件打进 jar 的 `BOOT-INF/classes/`，
包括被 `.gitignore` 忽略的配置文件。密钥一旦进 jar，就会随构建产物分发到服务器
和镜像层里，`SPRING_PROFILES_ACTIVE=dev` 时更会被直接读取。

放在 `config/` 目录则天然不会成为 classpath 资源，不会被任何打包环节带走。

## 怎么用

Spring Boot 会自动加载**工作目录**下的 `./config/`，所以：

```bash
cd Linxing_Agent
cp config/application-dev.example.yaml config/application-dev.yaml   # 按需创建
mvn spring-boot:run          # 自动加载 config/application-dev.yaml
```

IDE 里把运行配置的工作目录设为 `Linxing_Agent` 即可，无需额外参数。

## 生产环境

生产不读这个目录，所有配置通过环境变量注入（见 `deploy/.env.example`）。
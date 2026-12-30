# 第 5 周 · 团队记忆后端

## 启动与身份

在项目根目录运行 `.\mvnw.cmd package`。默认聊天和提炼模型为 DeepSeek 的 `deepseek-flash`，向量嵌入仍由 Ollama 提供。DeepSeek 的服务密钥可通过环境变量 `DEEPSEEK_API_KEY` 配置，也可放在仅本机使用的 `.local/deepseek.properties` 中，格式为 `DEEPSEEK_API_KEY=<服务密钥>`。这个文件由 Git 忽略。没有配置时，`start.ps1` 会使用原有的 Windows 加密凭据或提示输入。

团队 API 使用独立的 **User Key**。下面的 PowerShell 示例生成三个临时测试身份。在本机将各自的 Key 提供给对应的测试客户端。服务端通过 `MEMORY_USER_KEYS` 读取映射，不接受请求体中的调用者身份。

```powershell
$alice = [guid]::NewGuid().ToString('N')
$bob = [guid]::NewGuid().ToString('N')
$carol = [guid]::NewGuid().ToString('N')
$env:MEMORY_USER_KEYS = "alice=$alice,bob=$bob,carol=$carol"
$env:MEMORY_VECTOR_ENABLED = 'false'
.\start.ps1 -SQLite
```

- 每次调用会话、记忆和团队接口都传一个 `X-User-Key` 请求头。用户 ID 允许 1–64 位小写字母、数字、下划线和短横线，Key 长度为 16–256 个可见 ASCII 字符，不含逗号。用户 ID 是持久身份，换 Key 时保留 ID，切勿把已有 ID 分配给别人。
- 不配置 `MEMORY_USER_KEYS` 时，原单机页面只访问未绑定的单机数据，团队 API 关闭。配置后，团队会话与旧数据隔离，需通过 API 调用。旧页面没有团队登录入口。
- SQLite 自动建表。使用 MySQL 8 时，空库先执行 [sql/mysql.sql](sql/mysql.sql)，再运行 `.\start.ps1`。应用在启动时补齐团队表，不会把原有会话自动分配给第一个团队。
- 启用向量检索时按[第三周说明](ROADMAP.md#当前-java-项目的第三周验收)启动 Milvus 和 Ollama。两路检索共用授权范围，大于 500 个候选时分批请求 Milvus，每批都带 ID 过滤。

## 权限规则

每个团队会话固定绑定一个成员、Agent 和属于该 Agent 的任务。本人才能读写这个会话。角色 `admin` 可以管理成员、创建 Agent 和任务。记忆的可见性、授权和绑定只由所有者修改。

下表表示**在对应 Agent 已绑定该版本的前提下**，谁能通过自己的会话搜索、引用、查看详情和原文。

| 可见范围 | 所有者 | 同团队其他成员，包括管理员 | 其他团队 |
| --- | --- | --- | --- |
| `private` | 可读 | 不可读 | 不可读 |
| `team` | 可读 | 可读 | 不可读 |
| `restricted` | 可读 | 仅指定成员可读 | 不可读 |

- 一个记忆版本对应一项资产，`memoryId` 即资产 ID。相同团队、所有者和事实键下的同值重述合并来源。更正产生的版本默认私有、未绑定，需单独共享。旧版仍按各自权限查看。
- 原文是整条用户消息。若一句话提取出多条记忆，需要同时有权读取这些记忆才能查看整条原文。其他成员无法通过共享记忆打开所有者的整个会话。共享前请检查原话中是否包含未被提取的敏感内容。
- 更改可见范围会清空旧授权。撤回团队共享可切回 `private`，撤回指定授权可删除对该成员的授权。移除成员会删除授予其的权限。解绑只影响对应 Agent。
- 下一次请求重新判权，包括摘要、长期偏好、已保存的引用、会话预览、聊天重试和后续对话。依赖失效权限的历史回复显示「[引用权限已失效]」。已经发送到客户端的内容无法收回。

## 用 API 验收 Atlas

也可以运行 `pwsh -File .\start-team-test.ps1`，然后打开 [团队测试页面](http://127.0.0.1:18085/team-test.html)。脚本使用临时 SQLite 和测试身份，真实调用 DeepSeek 提炼两条规则。切换 A、B 后各问一次，查看回答和原文。撤销 A 的授权后，页面会检查搜索和原文，再点「问 DeepSeek」验证新回答。点「恢复 A 的授权」可重跑。

所有请求以 `http://127.0.0.1:8080` 为基址，有正文时使用 `Content-Type: application/json`。下面的 `{team}`、`{agent}`、`{task}` 和 `{sid}` 分别替换为创建接口返回的 `id`。成功创建返回 201，更新授权和绑定返回 204。

| 顺序 | 调用 | 参数或结果 |
| --- | --- | --- |
| 1 | Alice 调用 `POST /teams` | `{"name":"A"}`，创建者成为管理员 |
| 2 | `PUT /teams/{team}/members/bob` | `{"role":"member"}` |
| 3 | `POST /teams/{team}/agents` | `{"name":"Builder"}` |
| 4 | `POST /teams/{team}/tasks` | `{"name":"发布","agentId":"{agent}"}` |
| 5 | Alice 和 Bob 分别调用 `POST /sessions` | `{"title":"Atlas","teamId":"{team}","agentId":"{agent}","taskId":"{task}"}`，分别保存各自的会话 ID |
| 6 | Alice 调用 `POST /sessions/{sid}/messages` | `{"id":"rule1","role":"user","content":"Atlas 的回归报告保留 14 天"}`，记录返回的 `seq` |
| 7 | Alice 调用 `GET /teams/{team}/assets` | 等待后台提炼完成，从自己的资产列表取 `memoryId`，下文记作 `{id}` |
| 8 | `PUT /teams/{team}/assets/{id}/visibility` | `{"visibility":"restricted"}` |
| 9 | `PUT /teams/{team}/assets/{id}/grants/bob` | 无正文。若第 8 步使用 `team` 则跳过本步 |
| 10 | `PUT /teams/{team}/agents/{agent}/assets/{id}` | 无正文 |
| 11 | Bob 调用 `POST /sessions/{sid}/chat` | `{"id":"c57020c8-ed8d-4620-b030-d6b301a09f41","content":"Atlas 的回归报告保留多少天？","useMemory":true,"independent":true}`，检查回答和 `recall.sources` |
| 12 | Bob 调用 `GET /memories/search?q=Atlas&sessionId={sid}` | 命中 14 天 |
| 13 | Bob 调用 `GET /memories/{id}/sources/{seq}?sessionId={sid}` | 返回第 6 步原文，也可用引用里的 `memoryId` 与 `sourceSeq` 拼出链接 |

把团队换成 B、成员换成 Carol、保留期换成 30 天，重复上述流程。每次新提问使用新 UUID，重试同一轮才复用 UUID。流式接口为 `POST /sessions/{sid}/chat/stream`。

Alice 调用 `DELETE /teams/{team}/assets/{id}/grants/bob` 后，Bob 用原会话重复第 12、13 步，应得到空列表和 404。重新授权后调用 `DELETE /teams/{team}/agents/{agent}/assets/{id}`，结果相同。

其他查询入口包括 `GET /teams`、`GET /teams/{team}`、`GET /teams/{team}/assets/{id}`（所有者查看授权和绑定）、`GET /sessions`。团队模式下 `GET /memories`、`GET /memories/context`、`GET /memories/{id}` 均需附带 `?sessionId={sid}`。删除成员使用 `DELETE /teams/{team}/members/{userId}`。

缺少或无效的 User Key 返回 401。缺少会话绑定参数返回 400，非管理员执行管理操作返回 403。不可读和不存在的资源统一返回 404。删除会话为幂等操作，对不可访问的会话不执行删除，返回 204。

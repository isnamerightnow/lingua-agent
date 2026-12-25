# Lingua Agent · 智能翻译助手

一款可在本机运行的中、英、日、韩翻译工作台。用同一套术语翻译短句、文档和聊天消息，查看数字与术语检查结果，也可以把认可的译文保存为后续翻译的参考。

**默认用本地模型，无需 API 密钥。** 首次安装需要联网下载依赖和模型。通义千问、Elasticsearch、Redis 和 MySQL 均可选。

## 快速运行

需要 JDK 21、Maven 3.9 和 Python 3.12。下方命令在项目根目录执行，模型下载约 490 MB。建议使用不含空格和中文的短路径，模型目录保持相对路径。

```bash
git clone https://github.com/isnamerightnow/lingua-agent.git
cd lingua-agent
python -m venv .venv
```

在 Windows PowerShell 中激活环境，或在 macOS / Linux 中使用对应命令。

```powershell
.\.venv\Scripts\Activate.ps1
```

```bash
source .venv/bin/activate
```

激活后运行以下命令。

```bash
python -m pip install -r engine/requirements.txt
python engine/get_model.py
mvn clean package
java -jar target/lingua-agent-1.0.0.jar
```

打开 [本机翻译工作台](http://127.0.0.1:7002/)，选择「填入示例」和「翻译」。首次翻译会加载模型。若模型下载中断，重跑下载脚本会跳过已校验的文件。`--check` 可单独核验 SHA-256，`--mirror` 可选择镜像。

## 三个使用场景

| 任务 | 操作 | 结果 |
| --- | --- | --- |
| 固定术语 | 添加英语到中文术语 `Meeting minutes → 会议纪要` | 单独翻译该标题时使用指定译法 |
| 翻译表格 | 上传包含产品名称、价格与求和公式的 XLSX | 翻译文本单元格，跳过数字和公式 |
| 双向交流 | 在「实时对话」页输入“你喜欢什么运动？”，再切换方向 | WebSocket 返回译文，历史页保存双语内容 |

Word 支持普通正文和表格段落。PDF 提取文本后生成双语对照稿。扫描件需先 OCR，复杂版式、超链接、图表及批注需人工复核。单份文件限 5 MB、80 个文本块和 6000 字，PDF 最多 20 页。

## 翻译流程

```mermaid
flowchart LR
    UI[浏览器] -->|REST / WebSocket| A[Spring Boot]
    A --> B[语种识别与术语匹配]
    B --> C[本地 M2M100]
    B -->|文本页手动启用| D[检索相似译例]
    D --> E[通义千问]
    E -->|调用失败| C
    C --> F[规则检查与结算]
    E --> F
    F --> G[(H2 / MySQL)]
```

- [翻译编排](src/main/java/cn/lingua/Agent.java) 根据语种和术语选择处理路径，检查数字变化、术语遗漏、译文长度和文字类型。检查结果只用于提示，不能代替语义审校。
- [本地引擎](engine/worker.py) 通过进程管道接收 JSON，使用 CTranslate2 运行 M2M100 INT8。文档和对话始终使用本地引擎。
- [译例检索](src/main/java/cn/lingua/Memory.java) 在云端翻译前按语言方向过滤，通过 Elasticsearch 全文检索获取最多两条参考译例。无搜索服务时使用本地字符串匹配。
- [结算逻辑](src/main/java/cn/lingua/Ledger.java) 通过数据库事务同步扣点、写入历史和流水。模拟支付只允许待支付订单入账一次。每 100 字扣 1 个演示点数，不足 100 字按 1 点，缓存命中也计点。没有真实付款或自动续费。

## 可选配置

| 环境变量 | 默认行为 |
| --- | --- |
| `LINGUA_PYTHON`、`LINGUA_WORKER`、`LINGUA_MODEL` | 分别使用 `python`、`engine/worker.py`、`model` |
| `LINGUA_DB`、`LINGUA_USER`、`LINGUA_PASS` | 默认使用 H2 文件库。切换 MySQL 时提供 JDBC URL 和有权在目标库建表、读写的专用账户 |
| `SPRING_DATA_REDIS_PORT` | 尝试连接本机 16379 端口。不可用时跳过缓存，译文缓存有效期为 30 分钟 |
| `LINGUA_SEARCH` | 设为 `true` 可连接本机 19280 端口的 Elasticsearch 8，使用独立索引 `lingua_examples_v1` |
| `LINGUA_CLOUD`、`DASHSCOPE_API_KEY` | 云端默认关闭。设为 `true`、提供有效密钥并在文本页勾选千问后才会调用。每个进程最多尝试两次，重启重置，可能产生费用 |

**数据边界**　此项目是单用户本机演示，缺少公网身份验证和多租户隔离，请保持本机监听。启用云端翻译时，原文、匹配术语与相关译例会发送至 DashScope。文本与对话历史保存在本机数据库，文档历史仅保存摘要，文档译文片段可能进入本机 Redis。删除历史不会清除已保存的译例或尚未过期的缓存。请只处理可信的测试文档，不要提交密钥、个人数据或模型文件。

## 验证

```bash
mvn test
python engine/get_model.py --check
```

19 项常规测试在隔离的 H2 内存库中运行，无需模型或云服务。另有 [集成脚本](engine/verify.py)，需要本机应用运行、Redis 可用且云端关闭。该脚本会在演示账户中写入术语、译文和模拟订单，请使用独立测试库。

```bash
python -m pip install -r engine/test-requirements.txt
python engine/verify.py --run-demo-transactions --out samples
```

集成脚本检查 12 个互译方向、WebSocket、三个导出格式的回读、异常不扣点和重复支付。详情见 [测试说明](TESTING.md)。

## 许可证

项目源码按 [GNU AGPL v3.0](LICENSE) 发布，SPDX 标识为 `AGPL-3.0-only`。依赖、模型和第三方服务各自适用其原有许可与条款。仓库不含模型权重。参见 [M2M100 原始模型](https://huggingface.co/facebook/m2m100_418M)、[INT8 转换版](https://huggingface.co/jncraton/m2m100_418M-ct2-int8) 和 [PyMuPDF 许可说明](https://pymupdf.readthedocs.io/en/latest/about.html#license-and-copyright)。

# 词库来源与导入

Flyway 初始化 12 条项目原创示例词条，授权为 CC0-1.0。考试分类用于验证多对多关系和组合筛选，覆盖量仅代表示例标签。

| 分类 | 种子条数 |
| --- | ---: |
| 小学 / 小考 | 2 |
| 初中 / 中考 | 1 |
| 高中 / 高考 | 2 |
| 大学英语四级 | 4 |
| 大学英语六级 | 4 |
| 考研英语 | 2 |
| 雅思 | 3 |
| 托福 | 2 |
| 通用英语 | 12 |

浏览器能提供英语语音时，样例词库通过浏览器合成发音。导入文件可额外提供合法授权的英、美发音地址。公开词典和正式考试词表的授权与覆盖量需以具体来源版本核实。

## 导入完整英语词库

`import-vocabulary-bundle.py` 读取用户提供的 1.0 版 `英语词汇库.json.gz`。它逐行校验压缩包内的词条与声明计数，并使用 MySQL 临时表分批载入。结尾在同一事务写入词条、释义、词形、例句和分类，成功提交后才对其他连接可见。需先应用 Flyway V16。

```sh
python3 scripts/import-vocabulary-bundle.py /path/to/英语词汇库.json.gz --validate-only
set -o pipefail
python3 scripts/import-vocabulary-bundle.py /path/to/英语词汇库.json.gz \
  | mysql --defaults-extra-file=/path/to/mysql-client.cnf --default-character-set=utf8mb4 lingua
```

Docker Compose 部署可以把 SQL 流送到容器内的 MySQL 客户端。已有数据库在导入前先备份。

```sh
set -o pipefail
python3 scripts/import-vocabulary-bundle.py /path/to/英语词汇库.json.gz \
  | docker compose --env-file deploy/.env -f deploy/compose.yaml exec -T mysql \
      sh -ec 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" --default-character-set=utf8mb4 "$MYSQL_DATABASE"'
```

查询沿用 `(language, normalized_lemma)` 唯一键。大小写等规范化后相同的记录共享一个词条，保留不同拼写及其释义，已有收藏 ID 继续有效。同版本重新导入时会替换该来源版本的词库明细，收藏、个人备注和视频语境存放在独立表中。数据包头部的来源、版本、许可证及署名完整保存在来源记录。源压缩包由本地用户提供，未随镜像分发。

识别不到发音地区的音标以「音标」标注。可用发音由浏览器语音提供。中文查词按原始简体或繁体释义匹配，常见中文连续词组使用全文索引。单字反查可能需要更长时间。

## 学习标签与来源词表

- 冠词、常用虚词和高频入门词可直接查词，仍可在通用词表中练习。学段和考试筛选省略这些基础词，这也包括出现在儿童高频词表中且十分常见的 A2 词。同一个词有多个学段标签时，学习筛选采用来源中最早的学段。同一参考来源在连续考试等级重复收录时，保留较早一级。来自独立词表的考试标签仍可用于筛选。
- 雅思等考试筛选用于备考复习，沿用第三方来源并略去基础词。雅思官方的词汇评分看实际使用的范围、准确性和得体性。 [IELTS 写作词汇评分说明](https://ielts.org/take-a-test/preparation-resources/writing-test-resources)
- 专业领域参考主释义和明确的术语。单个专业义项里的标记作为来源证据保留。常用多义词须有足够明确的专业含义才进入该领域筛选。

词库查询、视频词汇和新自测统一使用学习标签。词条默认优先显示一个等级、一个专业领域和一个主题，其余可在详情里展开。列表会优先显示当前筛选命中的标签。来源收录关系保留在原表。已导入的词库可使用原版本压缩包仅刷新标签，用法是在上面的导入命令中加 `--refresh-tags`。这一步只更新分类及其来源关系，既有词条 ID、释义、收藏、备注和答题记录可继续使用。

## 导入通用 CSV 或 JSON

在执行迁移后，使用 Python 3 和 MySQL 8 客户端导入 UTF-8 CSV 或 JSON。MySQL 登录参数可放入权限为 `0600` 的客户端配置文件。示例 CSV 包含 2 条记录，可独立导入。

```sh
python3 scripts/import-vocabulary.py scripts/vocabulary-sample.csv \
  --source "项目原创导入示例" --version 1.0 --license CC0-1.0 --validate-only
python3 scripts/import-vocabulary.py scripts/vocabulary-sample.csv \
  --source "项目原创导入示例" --version 1.0 --license CC0-1.0 \
  --defaults-extra-file /path/to/mysql-client.cnf --database lingua
```

CSV 列名见示例文件，`forms`、`categories`、`collocations` 使用 `|` 分隔。JSON 可以直接使用数组或 `{"entries":[…]}`。词条支持 `lemma`、`language`、`phoneticUk`、`phoneticUs`、`audioUk`、`audioUs`、`senses`（每项 `partOfSpeech`、`definitionNative`、`definitionLearning`）、`forms`（每项 `form`、`type`）、`examples`（每项 `learningText`、`nativeText`）、`categories` 和 `collocations`。

导入前校验全部记录并报告错误位置。同一语言和规范化词形只生成一条基础词条，同一批的重复记录会合并。重复导入同一来源版本会更新本次提交词条的该来源义项、词形、例句及分类。个人单词本、备注和快照由独立业务表保存。

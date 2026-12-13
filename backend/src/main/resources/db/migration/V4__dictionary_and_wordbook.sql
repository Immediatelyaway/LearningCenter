CREATE TABLE vocabulary_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(180) NOT NULL,
  version VARCHAR(64) NOT NULL,
  source_url VARCHAR(500) NULL,
  license VARCHAR(180) NOT NULL,
  metadata_json JSON NOT NULL,
  UNIQUE KEY vocabulary_source_version (name,version)
);

CREATE TABLE vocabulary_category (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(32) NOT NULL UNIQUE,
  name VARCHAR(80) NOT NULL,
  description VARCHAR(200) NULL
);

CREATE TABLE dictionary_entry (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  language VARCHAR(64) NOT NULL,
  lemma VARCHAR(200) NOT NULL,
  normalized_lemma VARCHAR(200) COLLATE utf8mb4_bin NOT NULL,
  phonetic_uk VARCHAR(180) NULL,
  phonetic_us VARCHAR(180) NULL,
  audio_uk VARCHAR(1000) NULL,
  audio_us VARCHAR(1000) NULL,
  source_id BIGINT NOT NULL,
  metadata_json JSON NOT NULL,
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE KEY dictionary_lemma (language,normalized_lemma),
  FOREIGN KEY (source_id) REFERENCES vocabulary_source(id)
);

CREATE TABLE dictionary_sense (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  entry_id BIGINT NOT NULL,
  part_of_speech VARCHAR(32) NOT NULL,
  definition_native TEXT NOT NULL,
  definition_learning TEXT NOT NULL,
  sort_order INT NOT NULL,
  source_id BIGINT NOT NULL,
  FOREIGN KEY (entry_id) REFERENCES dictionary_entry(id) ON DELETE CASCADE,
  FOREIGN KEY (source_id) REFERENCES vocabulary_source(id),
  INDEX sense_entry_order (entry_id,sort_order,id)
);

CREATE TABLE dictionary_form (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  entry_id BIGINT NOT NULL,
  form VARCHAR(200) NOT NULL,
  normalized_form VARCHAR(200) COLLATE utf8mb4_bin NOT NULL,
  form_type VARCHAR(32) NOT NULL,
  source_id BIGINT NOT NULL,
  UNIQUE KEY dictionary_form_unique (entry_id,normalized_form,form_type,source_id),
  INDEX dictionary_form_lookup (normalized_form,entry_id),
  FOREIGN KEY (entry_id) REFERENCES dictionary_entry(id) ON DELETE CASCADE,
  FOREIGN KEY (source_id) REFERENCES vocabulary_source(id)
);

CREATE TABLE dictionary_example (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  entry_id BIGINT NOT NULL,
  sense_id BIGINT NULL,
  learning_text TEXT NOT NULL,
  native_text TEXT NOT NULL,
  source_id BIGINT NOT NULL,
  FOREIGN KEY (entry_id) REFERENCES dictionary_entry(id) ON DELETE CASCADE,
  FOREIGN KEY (sense_id) REFERENCES dictionary_sense(id) ON DELETE SET NULL,
  FOREIGN KEY (source_id) REFERENCES vocabulary_source(id)
);

CREATE TABLE dictionary_entry_category (
  entry_id BIGINT NOT NULL,
  category_id BIGINT NOT NULL,
  source_id BIGINT NOT NULL,
  PRIMARY KEY (entry_id,category_id,source_id),
  INDEX dictionary_in_category (category_id,entry_id),
  FOREIGN KEY (entry_id) REFERENCES dictionary_entry(id) ON DELETE CASCADE,
  FOREIGN KEY (category_id) REFERENCES vocabulary_category(id),
  FOREIGN KEY (source_id) REFERENCES vocabulary_source(id)
);

CREATE TABLE user_word (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  entry_id BIGINT NULL,
  language VARCHAR(64) NOT NULL,
  lemma VARCHAR(200) NOT NULL,
  normalized_lemma VARCHAR(200) COLLATE utf8mb4_bin NOT NULL,
  custom_definition TEXT NULL,
  note TEXT NULL,
  mastery_status VARCHAR(16) NOT NULL DEFAULT 'UNLEARNED',
  last_reviewed_at TIMESTAMP(3) NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE KEY user_word_lemma (user_id,language,normalized_lemma),
  INDEX user_word_mastery (user_id,mastery_status),
  INDEX user_word_chronology (user_id,created_at,id),
  FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
  FOREIGN KEY (entry_id) REFERENCES dictionary_entry(id) ON DELETE SET NULL
);

CREATE TABLE user_word_context (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_word_id BIGINT NOT NULL,
  video_id BIGINT NULL,
  track_id BIGINT NULL,
  segment_id BIGINT NULL,
  segment_key VARCHAR(160) NULL,
  start_ms BIGINT NOT NULL,
  learning_text TEXT NOT NULL,
  native_text TEXT NOT NULL,
  context_key CHAR(64) CHARACTER SET ascii NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY user_word_context_key (user_word_id,context_key),
  INDEX user_word_context_video (video_id,user_word_id),
  FOREIGN KEY (user_word_id) REFERENCES user_word(id) ON DELETE CASCADE,
  FOREIGN KEY (video_id) REFERENCES video(id) ON DELETE SET NULL,
  FOREIGN KEY (track_id) REFERENCES subtitle_track(id) ON DELETE SET NULL,
  FOREIGN KEY (segment_id) REFERENCES subtitle_segment(id) ON DELETE SET NULL
);

CREATE TABLE word_tag (
  user_word_id BIGINT NOT NULL,
  tag_id BIGINT NOT NULL,
  PRIMARY KEY (user_word_id,tag_id),
  FOREIGN KEY (user_word_id) REFERENCES user_word(id) ON DELETE CASCADE,
  FOREIGN KEY (tag_id) REFERENCES user_tag(id) ON DELETE CASCADE
);

INSERT INTO vocabulary_category(code,name) VALUES
('PRIMARY','小学 / 小考'),('JUNIOR','初中 / 中考'),('SENIOR','高中 / 高考'),
('CET4','大学英语四级'),('CET6','大学英语六级'),('POSTGRAD','考研英语'),('IELTS','雅思'),
('TOEFL','托福'),('GENERAL','通用英语');

INSERT INTO vocabulary_source(id,name,version,license,metadata_json)
VALUES (1,'项目原创示例词库','1.0','CC0-1.0',JSON_OBJECT('sample',true));

INSERT INTO dictionary_entry(id,language,lemma,normalized_lemma,phonetic_uk,phonetic_us,source_id,metadata_json) VALUES
(1,'en','challenge','challenge','/ˈtʃælɪndʒ/','/ˈtʃælɪndʒ/',1,JSON_OBJECT()),
(2,'en','significant','significant','/sɪɡˈnɪfɪkənt/','/sɪɡˈnɪfɪkənt/',1,JSON_OBJECT()),
(3,'en','encounter','encounter','/ɪnˈkaʊntə/','/ɪnˈkaʊntər/',1,JSON_OBJECT()),
(4,'en','take a closer look','take a closer look',NULL,NULL,1,JSON_OBJECT()),
(5,'en','observe','observe','/əbˈzɜːv/','/əbˈzɜːrv/',1,JSON_OBJECT()),
(6,'en','evidence','evidence','/ˈevɪdəns/','/ˈevɪdəns/',1,JSON_OBJECT()),
(7,'en','context','context','/ˈkɒntekst/','/ˈkɑːntekst/',1,JSON_OBJECT()),
(8,'en','good morning','good morning',NULL,NULL,1,JSON_OBJECT()),
(9,'en','hello','hello','/həˈləʊ/','/həˈloʊ/',1,JSON_OBJECT()),
(10,'en','document','document','/ˈdɒkjʊmənt/','/ˈdɑːkjəmənt/',1,JSON_OBJECT()),
(11,'en','summit','summit','/ˈsʌmɪt/','/ˈsʌmɪt/',1,JSON_OBJECT()),
(12,'en','practice','practice','/ˈpræktɪs/','/ˈpræktɪs/',1,JSON_OBJECT());

INSERT INTO dictionary_sense(entry_id,part_of_speech,definition_native,definition_learning,sort_order,source_id) VALUES
(1,'n.','挑战；需要努力解决的难题','A difficult situation that calls for effort.',1,1),
(1,'v.','质疑；向某人提出挑战','To question a claim or invite someone to compete.',2,1),
(2,'adj.','显著的；重要而值得注意的','Important or large enough to deserve attention.',1,1),
(3,'v.','遇到；遭遇（常指意料之外）','To meet or deal with something unexpectedly.',1,1),
(4,'phr.','更仔细地查看或研究','To examine something more carefully.',1,1),
(5,'v.','观察；留意','To watch carefully and notice details.',1,1),
(6,'n.','证据；有助于证实或否定观点的信息','Information that helps determine whether a claim is true.',1,1),
(7,'n.','上下文；背景','The circumstances or surrounding words that give something meaning.',1,1),
(8,'phr.','早上好','A greeting used in the morning.',1,1),
(9,'int.','你好；喂','A word used to greet someone or get their attention.',1,1),
(10,'n.','文档；记载信息的文件','A written or digital record of information.',1,1),
(10,'v.','记录；用文件或影像记载','To make a record of what happened.',2,1),
(11,'n.','山顶；峰会','The highest point of a mountain or a meeting between leaders.',1,1),
(12,'n.','练习；反复训练','Repeated work intended to improve a skill.',1,1),
(12,'v.','练习','To repeat an activity deliberately to improve at it.',2,1);

INSERT INTO dictionary_form(entry_id,form,normalized_form,form_type,source_id) VALUES
(1,'challenges','challenges','plural',1),(1,'challenged','challenged','past',1),(1,'challenging','challenging','participle',1),
(2,'significantly','significantly','adverb',1),
(3,'encountered','encountered','past',1),(3,'encounters','encounters','present',1),(3,'encountering','encountering','participle',1),
(5,'observed','observed','past',1),(5,'observing','observing','participle',1),
(7,'contexts','contexts','plural',1),(10,'documents','documents','plural',1),(10,'documented','documented','past',1),
(11,'summits','summits','plural',1),(12,'practiced','practiced','past',1),(12,'practicing','practicing','participle',1),
(12,'practise','practise','alternative',1);

INSERT INTO dictionary_example(entry_id,learning_text,native_text,source_id) VALUES
(1,'The last part of the walk was a challenge.','徒步的最后一段很有挑战性。',1),
(2,'The new timetable made a significant difference.','新的时间表带来了明显的变化。',1),
(3,'We encountered a narrow bridge on our way up.','我们上山途中遇到了一座窄桥。',1),
(4,'Take a closer look at the label before you open it.','打开前仔细看一看标签。',1),
(5,'We stopped to observe a bird by the water.','我们停下来观察水边的一只鸟。',1),
(6,'Her notes contain evidence that the plan is working.','她的笔记里有证据表明计划正在奏效。',1),
(7,'The sentence is easier to understand in context.','把这句话放在上下文中更容易理解。',1),
(8,'Good morning. The room is open now.','早上好。房间现在开了。',1),
(9,'Hello, are you ready to start?','你好，准备好开始了吗？',1),
(10,'Save the document before closing the window.','关闭窗口前先保存文档。',1),
(11,'The clouds cleared just below the summit.','快到山顶时，云散开了。',1),
(12,'A little practice each day helps.','每天练习一点就有帮助。',1);

INSERT INTO dictionary_entry_category(entry_id,category_id,source_id)
SELECT e.id,c.id,1 FROM dictionary_entry e JOIN vocabulary_category c ON c.code='GENERAL';

INSERT INTO dictionary_entry_category(entry_id,category_id,source_id)
SELECT e.id,c.id,1 FROM dictionary_entry e JOIN vocabulary_category c ON
    (e.id IN (1,3,5,7) AND c.code='CET4') OR (e.id IN (2,3,6,7) AND c.code='CET6') OR
    (e.id IN (2,6) AND c.code='POSTGRAD') OR (e.id IN (6,7,11) AND c.code='IELTS') OR
    (e.id IN (5,6) AND c.code='TOEFL') OR (e.id IN (8,9) AND c.code='PRIMARY') OR
    (e.id=12 AND c.code='JUNIOR') OR (e.id IN (1,10) AND c.code='SENIOR');

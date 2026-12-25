CREATE TABLE IF NOT EXISTS wallet (
 id INT PRIMARY KEY, balance INT NOT NULL, planname VARCHAR(24) NOT NULL, expires BIGINT NOT NULL
);
INSERT IGNORE INTO wallet(id,balance,planname,expires) VALUES(1,200,'体验账户',0);
CREATE TABLE IF NOT EXISTS purchases (
 id VARCHAR(40) PRIMARY KEY, planname VARCHAR(24) NOT NULL, duration_days INT NOT NULL, credits INT NOT NULL, price INT NOT NULL,
 status VARCHAR(16) NOT NULL, created BIGINT NOT NULL, paid BIGINT
);
CREATE TABLE IF NOT EXISTS movements (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, change_amt INT NOT NULL, note VARCHAR(100) NOT NULL, created BIGINT NOT NULL
);
CREATE TABLE IF NOT EXISTS glossary (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, src VARCHAR(8) NOT NULL, dst VARCHAR(8) NOT NULL, term VARCHAR(100) NOT NULL,
 preferred VARCHAR(150) NOT NULL, UNIQUE(src,dst,term)
);
CREATE TABLE IF NOT EXISTS translations (
 id VARCHAR(40) PRIMARY KEY, kind VARCHAR(16) NOT NULL, src VARCHAR(8) NOT NULL, dst VARCHAR(8) NOT NULL,
 original TEXT NOT NULL, translated TEXT NOT NULL, engine VARCHAR(80) NOT NULL,
 cost INT NOT NULL, created BIGINT NOT NULL, issues VARCHAR(500) NOT NULL
);
CREATE TABLE IF NOT EXISTS examples (
 id VARCHAR(40) PRIMARY KEY, src VARCHAR(8), dst VARCHAR(8), original TEXT, translated TEXT
);
INSERT IGNORE INTO examples VALUES('warehouse','zh','en','系统每小时更新一次库存记录。','The system updates inventory records every hour.');
INSERT IGNORE INTO examples VALUES('unit','zh','en','本次发布包含订单管理和翻译记忆功能。','This release includes order management and translation memory.');
INSERT IGNORE INTO examples VALUES('appointment','en','zh','The meeting is scheduled for Friday at 10:00.','会议安排在周五 10:00。');

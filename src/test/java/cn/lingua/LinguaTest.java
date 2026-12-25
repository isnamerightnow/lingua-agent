package cn.lingua;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
    properties = {
      "lingua.cloud=false",
      "lingua.search=false",
      "spring.datasource.url=jdbc:h2:mem:tests;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "spring.data.redis.port=1"
    })
class LinguaTest {
  @Autowired Ledger ledger;
  @Autowired JdbcTemplate db;
  @Autowired Memory memory;
  @Autowired Agent agent;

  @BeforeEach
  void clean() {
    for (String table : List.of("movements", "glossary", "purchases", "translations"))
      db.update("delete from " + table);
    db.update("update wallet set balance=200,expires=0,planname='demo' where id=1");
  }

  @Test
  void detectScripts() {
    assertEquals("ja", Agent.detect("今日は"));
    assertEquals("ko", Agent.detect("한국어"));
    assertEquals("zh", Agent.detect("你好"));
    assertEquals("en", Agent.detect("Hello"));
  }

  @Test
  void languageValidation() {
    assertThrows(IllegalArgumentException.class, () -> Agent.languages("xx", "zh"));
    assertThrows(IllegalArgumentException.class, () -> Agent.languages("en", "en"));
  }

  @Test
  void priceBoundary() {
    assertEquals(1, Agent.cost("中".repeat(100)));
    assertEquals(2, Agent.cost("汉".repeat(101)));
  }

  @Test
  void safeInput() {
    for (String t : List.of(" ", "123", "z".repeat(2001)))
      assertThrows(
          IllegalArgumentException.class,
          () -> agent.translate(new Query(t, "en", "zh", false), "文本"));
    assertEquals(200, ledger.account().balance());
  }

  @Test
  void flagNumbers() {
    assertTrue(Agent.check("15 minutes", "十分钟", "zh", List.of()).contains("数字"));
  }

  @Test
  void flagUntranslated() {
    assertTrue(Agent.check("Hi", "Hi", "zh", List.of()).contains("目标语言"));
  }

  @Test
  void flagTerms() {
    var t = new Term(0, "en", "zh", "Total", "合计");
    assertTrue(Agent.check("Total", "全集", "zh", List.of(t)).contains("术语"));
    assertEquals("", Agent.check("Total", "合计", "zh", List.of(t)));
  }

  @Test
  void regexAndWords() {
    assertTrue(Memory.contains("Use C++ today", "C++"));
    assertFalse(Memory.contains("earth", "art"));
    assertTrue(Memory.contains("天气系统", "系统"));
  }

  @Test
  void lexicon() {
    var t = new Term(0, "en", "zh", "Total", "合计");
    memory.add(t);
    assertThrows(IllegalArgumentException.class, () -> memory.add(t));
    assertEquals("合计", agent.local("Total", "en", "zh", memory.terms()));
    memory.remove(memory.terms().getFirst().id());
    assertTrue(memory.terms().isEmpty());
  }

  @Test
  void retrievalWithoutEs() {
    assertFalse(memory.find("库存记录", "zh", "en").isEmpty());
  }

  @Test
  void cloudLocked() {
    assertFalse(agent.qwen.ready());
  }

  @Test
  void invalidFile() {
    assertThrows(
        IllegalArgumentException.class, () -> agent.document(new byte[] {1}, "exe", "zh", "en"));
    assertEquals(200, ledger.account().balance());
  }

  @Test
  void cancelledCannotSettle() {
    Order o = ledger.create(0);
    ledger.settle(o.id(), false);
    assertEquals("cancelled", ledger.settle(o.id(), true).status());
    assertEquals(200, ledger.account().balance());
  }

  @Test
  void doublePayment() {
    Order o = ledger.create(1);
    ledger.settle(o.id(), true);
    ledger.settle(o.id(), true);
    assertEquals(16200, ledger.account().balance());
    assertEquals(1, db.queryForObject("select count(*) from movements", Integer.class));
  }

  @Test
  void renewExtends() {
    ledger.settle(ledger.create(0).id(), true);
    long date = ledger.account().expires();
    ledger.settle(ledger.create(0).id(), true);
    assertEquals(30 * 86400000L, ledger.account().expires() - date);
  }

  Entry entry(int cost) {
    return new Entry(
        UUID.randomUUID().toString(), "文本", "en", "zh", "Test", "测试", "local", cost, 1L, "");
  }

  @Test
  void rollbackOnHistoryError() {
    var e = entry(15);
    ledger.commit(e);
    assertThrows(Exception.class, () -> ledger.commit(e));
    assertEquals(185, ledger.account().balance());
    assertEquals(1, ledger.history().size());
  }

  @Test
  void rejectOverdraft() {
    assertThrows(IllegalArgumentException.class, () -> ledger.commit(entry(201)));
    assertEquals(200, ledger.account().balance());
  }

  @Test
  void race() throws Exception {
    try (var pool = Executors.newFixedThreadPool(8)) {
      List<Future<Boolean>> fs = new ArrayList<>();
      for (int i = 0; i < 8; i++)
        fs.add(
            pool.submit(
                () -> {
                  try {
                    ledger.commit(entry(80));
                    return true;
                  } catch (IllegalArgumentException e) {
                    return false;
                  }
                }));
      int n = 0;
      for (var f : fs) if (f.get()) n++;
      assertEquals(2, n);
      assertEquals(40, ledger.account().balance());
    }
  }

  @Test
  void historyRemoval() {
    var e = entry(2);
    ledger.commit(e);
    ledger.delete(e.id());
    assertTrue(ledger.history().isEmpty());
    assertEquals(198, ledger.account().balance());
  }
}

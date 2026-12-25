package cn.lingua;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
    properties = {
      "lingua.cloud=true",
      "spring.datasource.url=jdbc:h2:mem:probe;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
      "spring.datasource.username=sa",
      "spring.datasource.password="
    })
@EnabledIfEnvironmentVariable(named = "LINGUA_PROBE", matches = "ONE_PUBLIC_SENTENCE")
class PublicProbe {
  @Autowired Qwen qwen;
  @Autowired Memory memory;

  @Test
  void publicSentence() throws Exception {
    String source = "系统每 15 分钟更新一次库存记录。";
    var refs =
        memory.find(source, "zh", "en").stream().filter(e -> e.id().equals("warehouse")).toList();
    var terms = List.of(new Term(1, "zh", "en", "库存记录", "inventory records"));
    System.out.println("SEARCH " + memory.online + " " + refs.size());
    String out;
    try {
      out = qwen.translate(source, "zh", "en", terms, refs);
    } catch (Exception ex) {
      System.out.println(
          "CALL FAILURE "
              + ex.getClass().getSimpleName()
              + " attempts "
              + qwen.guard.attempts.get());
      Assertions.fail("Provider unavailable");
      return;
    }
    System.out.println("RESPONSE " + out + " attempts " + qwen.guard.attempts.get());
    Assertions.assertEquals(1, qwen.guard.attempts.get());
    Assertions.assertFalse(refs.isEmpty());
    Assertions.assertTrue(out.toLowerCase().contains("inventory records") && out.contains("15"));
    Files.writeString(Path.of("target/translation-example.txt"), out);
  }
}

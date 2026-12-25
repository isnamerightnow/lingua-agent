package cn.lingua;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@RestController
@RequestMapping("/api")
class Api {
  final Agent agent;
  final Ledger ledger;
  final Memory memory;

  Api(Agent a, Ledger l, Memory m) {
    agent = a;
    ledger = l;
    memory = m;
  }

  @GetMapping("/settings")
  Object settings() {
    return Map.of(
        "account", ledger.account(), "cloud", agent.qwen.ready(), "search", memory.online);
  }

  @PostMapping("/translate")
  Result translate(@RequestBody Query q) {
    return agent.translate(q, "文本");
  }

  @GetMapping("/terms")
  List<Term> terms() {
    return memory.terms();
  }

  @PostMapping("/terms")
  void add(@RequestBody Term term) {
    memory.add(term);
  }

  @DeleteMapping("/terms/{id}")
  void remove(@PathVariable long id) {
    memory.remove(id);
  }

  @GetMapping("/history")
  List<Entry> history() {
    return ledger.history();
  }

  @DeleteMapping("/history/{id}")
  void forget(@PathVariable String id) {
    ledger.delete(id);
  }

  @PostMapping("/history/{id}/remember")
  void save(@PathVariable String id) {
    memory.remember(id);
  }

  @GetMapping("/billing")
  Object billing() {
    return ledger.overview();
  }

  @PostMapping("/orders/{index}")
  Order order(@PathVariable int index) {
    return ledger.create(index);
  }

  @PostMapping("/orders/{id}/simulate")
  Order simulate(@PathVariable String id) {
    return ledger.settle(id, true);
  }

  @PostMapping("/orders/{id}/cancel")
  Order cancel(@PathVariable String id) {
    return ledger.settle(id, false);
  }

  @PostMapping(value = "/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  ResponseEntity<byte[]> doc(
      @RequestParam MultipartFile file,
      @RequestParam String src,
      @RequestParam String dst,
      @RequestHeader("X-Lingua") String requested)
      throws Exception {
    String name = Objects.toString(file.getOriginalFilename(), "");
    String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    var d = agent.document(file.getBytes(), ext, src, dst);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header("Content-Disposition", "attachment; filename=translation." + ext)
        .header("X-Points", "" + d.cost())
        .header("X-Balance", "" + d.balance())
        .header("X-Blocks", "" + d.count())
        .header("X-Warnings", "" + d.warnings())
        .body(d.bytes());
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    IllegalStateException.class,
    MaxUploadSizeExceededException.class
  })
  ResponseEntity<?> problem(Exception e) {
    return ResponseEntity.badRequest()
        .body(
            Map.of(
                "message",
                e instanceof MaxUploadSizeExceededException
                    ? "文件不能超过 5 MB。"
                    : Objects.toString(e.getMessage(), "输入无效")));
  }
}

@Configuration
@EnableWebSocket
class Conversation implements WebSocketConfigurer {
  private final Agent agent;
  private final ObjectMapper mapper;

  Conversation(Agent agent, ObjectMapper mapper) {
    this.agent = agent;
    this.mapper = mapper;
  }

  public void registerWebSocketHandlers(WebSocketHandlerRegistry reg) {
    reg.addHandler(
        new TextWebSocketHandler() {
          @Override
          public void handleTextMessage(WebSocketSession s, TextMessage msg) throws Exception {
            Object reply;
            try {
              Query q = mapper.readValue(msg.getPayload(), Query.class);
              reply = agent.translate(new Query(q.text(), q.src(), q.dst(), false), "对话");
            } catch (IllegalArgumentException e) {
              reply = Map.of("message", e.getMessage());
            } catch (Exception e) {
              reply = Map.of("message", "无法翻译该消息，请检查输入或重试。");
            }
            s.sendMessage(new TextMessage(mapper.writeValueAsString(reply)));
          }
        },
        "/conversation");
  }
}

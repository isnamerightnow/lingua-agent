package cn.lingua;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@SpringBootApplication
@Controller
public class LinguaApplication {
  public static void main(String[] args) {
    SpringApplication.run(LinguaApplication.class, args);
  }

  @GetMapping("/")
  String home() {
    return "index";
  }
}

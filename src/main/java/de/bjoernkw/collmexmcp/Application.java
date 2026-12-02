package de.bjoernkw.collmexmcp;

import com.github.bjoernkw.collmex.*;
import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {
  public static void main(String[] args) {
    SpringApplication.run(Application.class, args);
  }

  interface Exchange {
    List<CollmexRecord> send(List<CollmexRecord> requests) throws IOException, InterruptedException;
  }

  @Bean
  Exchange exchange(
      @Value("${COLLMEX_TENANT}") String tenant,
      @Value("${COLLMEX_USERNAME}") String user,
      @Value("${COLLMEX_PASSWORD}") String password) {
    var client = new CollmexClient(tenant, user, password);
    return requests -> client.exchange(requests).records();
  }
}

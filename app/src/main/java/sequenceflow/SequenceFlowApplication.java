package sequenceflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class SequenceFlowApplication {

    public static void main(String[] args) {

        SpringApplication app =
                new SpringApplication(SequenceFlowApplication.class);

     

        app.run(args);
    }
}

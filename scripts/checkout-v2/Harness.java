import org.springframework.boot.SpringApplication;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;

// Launch the production application with the broker relay offline.
public class Harness {
    public static void main(String[] args) throws Exception {
        var app = new SpringApplication(Class.forName(System.getenv("SERVICE_CLASS")));
        app.addInitializers(ctx -> ctx.addBeanFactoryPostProcessor(factory -> {
            var registry = (BeanDefinitionRegistry) factory;
            if (registry.containsBeanDefinition("orderOutboxPublisher"))
                registry.removeBeanDefinition("orderOutboxPublisher");
        }));
        var context = app.run(args);
        if (context.containsBean("checkoutGate")) {
            var gate = context.getBean("checkoutGate");
            var change = gate.getClass().getMethod("change", int.class, long.class, boolean.class, String.class);
            var input = new java.util.Scanner(System.in);
            while (input.hasNextLong()) {
                long generation = input.nextLong();
                change.invoke(gate, 1, generation, input.nextBoolean(), "isolated-test");
            }
        }
    }
}

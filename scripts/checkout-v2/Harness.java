import org.springframework.boot.SpringApplication;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;

// Launch the production application with the broker relay offline.
public class Harness {
    public static void main(String[] args) throws Exception {
        var app = new SpringApplication(Class.forName(System.getenv("SERVICE_CLASS")));
        app.addInitializers(ctx -> ctx.addBeanFactoryPostProcessor(factory -> {
            var registry = (BeanDefinitionRegistry) factory;
            if (registry.containsBeanDefinition("paymentOutboxPublisher"))
                registry.removeBeanDefinition("paymentOutboxPublisher");
            if (registry.containsBeanDefinition("orderOutboxPublisher"))
                registry.removeBeanDefinition("orderOutboxPublisher");
        }));
        var context = app.run(args);
        var input = new java.util.Scanner(System.in);
        var json = context.getBean(tools.jackson.databind.json.JsonMapper.class);
        while (input.hasNextLine()) {
            var parts = input.nextLine().split(" ", 3);
            if (parts.length == 2) {
                var gate = context.getBean("checkoutGate");
                var change = gate.getClass().getMethod("change", int.class, long.class, boolean.class, String.class);
                change.invoke(gate, 1, Long.parseLong(parts[0]), Boolean.parseBoolean(parts[1]), "isolated-test");
                continue;
            }
            // Deliver a persisted Outbox payload through the real listener, without a broker.
            try {
                var bean = context.getBean(parts[1]);
                if (parts[2].equals("reconcile")) {
                    bean.getClass().getMethod("reconcile").invoke(bean);
                } else {
                    var method = java.util.Arrays.stream(bean.getClass().getMethods())
                        .filter(m -> m.getName().equals("onMessage") && !m.isBridge()
                                && m.getParameterTypes()[0] != Object.class).findFirst().orElseThrow();
                    Object message = json.readValue(parts[2], method.getParameterTypes()[0]);
                    method.invoke(bean, message);
                }
                System.out.println("ACK-" + parts[0]);
            } catch (Exception e) {
                e.printStackTrace();
                System.out.println("FAIL-" + parts[0]);
            }
        }
    }
}

import java.util.Scanner;
import java.util.concurrent.*;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import java.util.Base64;

public class RetryProbe {
    public static void main(String[] args) throws Exception {
        var input = new Scanner(System.in);
        var payload = Base64.getDecoder().decode(input.nextLine());
        var producer = new DefaultMQProducer("isolatedSender");
        var consumer = new DefaultMQPushConsumer("isolatedMember");
        var done = new CountDownLatch(1);
        String address = "127.0.0.1:9876";
        producer.setNamesrvAddr(address);
        consumer.setNamesrvAddr(address);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.subscribe("order-refunded", "*");
        consumer.registerMessageListener((MessageListenerConcurrently) (list, context) -> {
            var msg = list.get(0);
            System.out.println("DELIVERY " + msg.getReconsumeTimes() + " " +
                    Base64.getEncoder().encodeToString(msg.getBody()));
            if (!input.nextLine().equals("applied")) throw new IllegalStateException();
            if (msg.getReconsumeTimes() == 0) {
                context.setDelayLevelWhenNextConsume(1);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
            done.countDown();
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        });
        consumer.setPollNameServerInterval(2000);
        producer.setPollNameServerInterval(2000);
        producer.start();
        try {
            for (int i = 0; ; i++) {
                try {
                    if (!producer.fetchPublishMessageQueues("order-refunded").isEmpty()) break;
                } catch (org.apache.rocketmq.client.exception.MQClientException unavailable) {
                    if (i >= 40) throw unavailable;
                }
                if (i >= 40) throw new IllegalStateException("topic not registered");
                Thread.sleep(1000);
            }
            consumer.start();
            producer.send(new Message("order-refunded", payload));
            if (!done.await(90, TimeUnit.SECONDS)) throw new IllegalStateException("no retry");
            Thread.sleep(1000);
        } finally {
            consumer.shutdown();
            producer.shutdown();
        }
    }
}

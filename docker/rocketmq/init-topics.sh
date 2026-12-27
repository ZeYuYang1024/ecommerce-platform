#!/bin/bash
# RocketMQ Topic 初始化脚本
# 在 docker-compose up -d rocketmq-broker 之后执行
# 用法: bash docker/rocketmq/init-topics.sh

BROKER_CONTAINER="ecommerce-rmq-broker"
NAMESRV="rocketmq-namesrv:9876"

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
python3 "$SCRIPT_DIR/provision-merchant-topics.py" \
    --nameserver "$NAMESRV" --cluster DefaultCluster --queues 4 --wait-for-broker 45 -- \
    docker exec "$BROKER_CONTAINER" || exit "$?"

# 定义所有 topic（topic名称 队列数）
TOPICS=(
    "order-created:4"
    "order-cancelled:4"
    "seckill-order:4"
    "seckill-stock-release:4"
    "order-paid:4"
    "product-created:4"
    "coupon-release:4"
    "recommendation-signal:4"
)

for entry in "${TOPICS[@]}"; do
    TOPIC="${entry%%:*}"
    QUEUES="${entry##*:}"
    echo -n "Creating topic $TOPIC (queues=$QUEUES)... "
    docker exec $BROKER_CONTAINER ./mqadmin updateTopic \
        -n $NAMESRV \
        -c DefaultCluster \
        -t "$TOPIC" \
        -r "$QUEUES" \
        -w "$QUEUES" 2>&1 | grep -q "success" && echo "OK" || echo "FAILED"
done

echo "All topics initialized."

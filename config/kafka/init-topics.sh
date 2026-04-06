#!/bin/sh
# config/kafka/init-topics.sh
#
# Topic design decisions:
#
# order.created — 3 partitions, replication factor 3
#   3 partitions: allows 3 parallel consumer threads in one consumer group.
#   Partition count is the maximum parallelism for a consumer group — you cannot
#   have more consumers in a group than partitions. Adding partitions later is
#   possible but affects ordering guarantees: all messages for a user key
#   that were on partition 0 (hash(userId) % 3 = 0) may end up on a different
#   partition if you change to 4 total partitions.
#   Replication factor 3: survive 1 broker failure without data loss (RF-1 = 2 copies minimum).
#
# order.created.DLT — Dead Letter Topic
#   1 partition is fine: DLT messages are low volume (only truly failed messages).
#   Processed manually or by an operator replay job.
#
# inventory.updated — 3 partitions
#   Carries real-time stock change events for WebSocket broadcasting.

BOOTSTRAP="kafka-broker0:9092"

create_topic() {
  TOPIC=$1
  PARTITIONS=$2
  REPLICATION=$3
  echo "Creating topic: $TOPIC (partitions=$PARTITIONS, replication=$REPLICATION)"
  /opt/kafka/bin/kafka-topics.sh \\
    --create \\
    --bootstrap-server $BOOTSTRAP \\
    --topic $TOPIC \\
    --partitions $PARTITIONS \\
    --replication-factor $REPLICATION \\
    --if-not-exists
}

echo "Waiting 10s for Kafka cluster to stabilize..."
sleep 10

create_topic "order.created"       3 3
create_topic "order.created.DLT"   1 3
create_topic "inventory.updated"   3 3
create_topic "sale.event"          3 3
create_topic "sale.event.DLT"      1 3

echo ""
echo "✅ Kafka topics initialized."
echo "   Verify with:"
echo "   docker exec flashcore-kafka-broker0 /opt/kafka/bin/kafka-topics.sh --list --bootstrap-server kafka-broker0:9092"
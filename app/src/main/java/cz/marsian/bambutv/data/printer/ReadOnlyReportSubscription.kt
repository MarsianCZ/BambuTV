package cz.marsian.bambutv.data.printer

import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish
import com.hivemq.client.mqtt.mqtt3.message.subscribe.suback.Mqtt3SubAck
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** The only application MQTT subscription; this module exposes no publish operation. */
internal object ReadOnlyReportSubscription {
    fun subscribe(
        client: Mqtt3AsyncClient,
        serial: String,
        onReport: Consumer<Mqtt3Publish>,
    ): CompletableFuture<Mqtt3SubAck> = client.subscribeWith()
        .topicFilter("device/$serial/report")
        .qos(MqttQos.AT_MOST_ONCE)
        .callback(onReport)
        .send()
}

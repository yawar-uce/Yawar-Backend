package ec.yawar.coldchain.application;

/**
 * Inbound port of the ingestor: a reading arrived from a sensor over MQTT. The MQTT adapter acknowledges the message
 * to the broker only when this method returns normally, so an implementation returns only after the reading is
 * safely handed on (to Kafka, YAW-242). Throwing means "not taken": the message stays unacknowledged and the
 * persistent session keeps it (backpressure without loss, YAW-DOC-07 §7.3.5).
 */
public interface ReadingIngestion {

    void ingest(RawReading reading);
}

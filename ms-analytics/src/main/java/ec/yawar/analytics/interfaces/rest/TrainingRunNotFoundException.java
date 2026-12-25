package ec.yawar.analytics.interfaces.rest;

/** No training run has the id that was asked for. */
class TrainingRunNotFoundException extends RuntimeException {

    TrainingRunNotFoundException() {
        super("No such training run");
    }
}

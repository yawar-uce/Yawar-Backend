package ec.yawar.distribution.domain;

/** ms-inventory has not answered the previous step of the request yet. Nothing changed. */
public class StepInProgressException extends RuntimeException {

    public static final String ERROR_CODE = "saga-step-in-progress";

    private final SagaStep step;

    public StepInProgressException(SagaStep step) {
        super("waiting for the answer to " + step);
        this.step = step;
    }

    public SagaStep step() {
        return step;
    }
}

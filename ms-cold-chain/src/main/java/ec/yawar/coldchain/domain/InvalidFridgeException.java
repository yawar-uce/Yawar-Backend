package ec.yawar.coldchain.domain;

/** A fridge that breaks a business rule. The message is a fixed English rule, never user input. */
public class InvalidFridgeException extends RuntimeException {

    public InvalidFridgeException(String rule) {
        super(rule);
    }
}

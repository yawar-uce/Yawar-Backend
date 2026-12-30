package ec.yawar.analytics.application.model;

/** What is said of the shortages. Read on every use, so a change of configuration applies without a restart. */
public interface ShortageSettings {

    /**
     * Whether the shortages computed from fictitious demand are published too. They always say that they are
     * fictitious; false unless somebody turned it on to show how the network reacts.
     */
    boolean publishDemoShortages();
}

package ec.yawar.coldchain.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Placeholder for the processing half until the processor exists (the next commit of YAW-242): it accepts every
 * record and does nothing with it. Only the fridge id and the size are logged, at debug level.
 */
@Service
class ReadingIntake implements ReadingProcessing {

    private static final Logger log = LoggerFactory.getLogger(ReadingIntake.class);

    @Override
    public void process(RawReading reading) {
        log.debug("reading of fridge {} processed ({} bytes), no processor yet", reading.fridgeId(),
                reading.payload().length);
    }
}

# coldchain-simulator

Simulated fridge sensors (YAW-242, RF-27, HU-17, ADR-049). Plain Java 21 and Eclipse Paho, one jar, 64 to 128 MiB.
It publishes `{"ts":"<ISO-8601>","temperature":4.02}` at QoS 1 on `yawar/coldchain/{fridgeId}/temp` with the sensor
account of the broker, which may write that topic and read nothing.

Local run (the fridge ids to register come from the log, or are set with `SIMULATOR_FRIDGE_IDS`):

    make up PROFILE="platform coldchain coldchain-simulator"
    SIMULATOR_SCENARIO=EXCURSION SIMULATOR_SCENARIO_START_S=30 SIMULATOR_SCENARIO_DURATION_S=300 \
      docker compose -f deploy/local/docker-compose.yml --profile coldchain-simulator up coldchain-simulator

| Variable | Default | Meaning |
|---|---|---|
| `MQTT_URL`, `MQTT_USER`, `MQTT_PASSWORD` | `tcp://localhost:1883`, empty | broker and sensor account (the password only from the environment) |
| `SIMULATOR_FRIDGE_IDS` | derived | comma-separated ids of registered fridges |
| `SIMULATOR_FRIDGES` | 1 | how many fridges when no ids are given (their ids derive from the seed), at most 500 |
| `SIMULATOR_RATE` | 0.2 | readings per second of each fridge, above 0 and at most 20 |
| `SIMULATOR_SEED` | 42 | same seed, same readings |
| `SIMULATOR_SCENARIO` | `NORMAL` | `NORMAL`, `DOOR_OPEN`, `EXCURSION`, `SENSOR_SILENCE` |
| `SIMULATOR_SCENARIO_FRIDGES` | all | how many of the first fridges follow the scenario (the others stay normal) |
| `SIMULATOR_SCENARIO_START_S`, `SIMULATOR_SCENARIO_DURATION_S` | 30, 120 | window of the scenario from the start of the run |
| `SIMULATOR_TEMP_MIN`, `SIMULATOR_TEMP_MAX` | 2, 6 | range of the simulated fridges (match the fridge being simulated) |
| `SIMULATOR_EXCURSION_DELTA`, `SIMULATOR_DOOR_PEAK_DELTA` | 2.5, 1.5 | degrees above the range maximum, degrees at the peak of a door left open |
| `SIMULATOR_RUN_SECONDS` | 0 | stop after this time, 0 runs until stopped |

Runs only where `YAWAR_ENV` is dev, local, test or ci (an allowlist: production, staging or a typo stop it), qa needs `SIMULATOR_ALLOW_QA=true`, and the Helm chart keeps it
`enabled: false` and refuses to render it in production.

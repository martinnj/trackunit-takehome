# Bulk configuration case: starter kit

Copy the `src/main` folder into your Spring Boot project.

| File | What it is |
|---|---|
| `java/.../gateway/DeviceGateway.java` | How your service talks to devices. Read the Javadoc: it describes how devices behave. |
| `java/.../gateway/DeviceDirectory.java` | Read-only lookup of device metadata (account, model, firmware). |
| `java/.../gateway/DeviceSimulator.java` | Fake fleet that implements both. Configure it through its builder. |
| `java/.../gateway/DeviceInfo.java`, `DeviceAck.java`, `AckStatus.java`, `GatewayUnavailableException.java` | Small types used by the above. |
| `resources/devices.csv` | 300 fictional devices. The simulator loads it from the classpath. |
| `resources/graphql/schema-sketch.graphqls` | A starting point for your GraphQL schema. Rename it to `schema.graphqls` and change it as you see fit. |

The Java files are written Java 11 style (no records) so they compile in any project.
Convert them to records if you like.

Wire it up as a bean, for example:

```java
@Bean(destroyMethod = "close")
DeviceSimulator deviceSimulator() {
    return DeviceSimulator.builder().build();
}
```

In tests, `DeviceSimulator.builder().timeScale(0.01).seed(42).build()` makes devices answer 100 times faster
and the randomness repeatable. `simulateLocalChange(...)` changes a device behind your service's back,
as if a technician did it on site.

Please don't change how the simulator behaves in the version you hand in.

All data is fictional. No real customers, machines or devices.

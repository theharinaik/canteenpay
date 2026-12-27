# Sources and third-party notices

The menu, hero and favicon are self-contained SVGs identified by the project owner as original CanteenPay artwork. The five gallery images show the application with synthetic local accounts. The captures omit provider pages and mask account and order fields. No third-party food photography is included.

The Maven Wrapper 3.3.4 launchers match the [Apache only-script distribution](https://repo.maven.apache.org/maven2/org/apache/maven/wrapper/maven-wrapper-distribution/3.3.4/) after line-ending normalization. Their headers, [Apache 2.0 license](apache-wrapper/LICENSE) and [ASF notice](apache-wrapper/NOTICE) apply to the wrapper. They do not license the CanteenPay application.

Maven retrieves libraries during the build. Selected licenses from the resolved POMs include Spring Core and OkHttp (Apache 2.0), Razorpay Java (MIT), Hibernate ORM (LGPL 2.1 or later), PostgreSQL JDBC (BSD-2-Clause) and test-only H2 (MPL 2.0 or EPL 1.0). Check all transitive notices before distributing a packaged JAR. Razorpay Checkout is loaded from the provider.

The [Spring Boot Razorpay example](https://github.com/iam-ssrivastav/springboot-razorpay-payment-gateway) was a learning reference. No endorsement is implied.

# syntax=docker/dockerfile:1.6
FROM rabbitmq:4.2.9-management@sha256:29cdbed2649e55c0af6deb5e5c0500f7c1c703b27393f428a6eb40865a3ce6a9

ADD --checksum=sha256:f168b2c09810cde3726961d31f38e3408e6a7fbff3929908d6f962061d8e70a1 https://github.com/rabbitmq/rabbitmq-delayed-message-exchange/releases/download/v4.2.0/rabbitmq_delayed_message_exchange-4.2.0.ez /opt/rabbitmq/plugins/
RUN chmod 644 /opt/rabbitmq/plugins/rabbitmq_delayed_message_exchange-4.2.0.ez \
    && rabbitmq-plugins enable --offline rabbitmq_delayed_message_exchange \
    && rm -f /var/lib/rabbitmq/.erlang.cookie

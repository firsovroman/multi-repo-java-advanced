FROM grafana/tempo:2.9.0 AS busybox

FROM grafana/loki:3.7.11
COPY --from=busybox /busybox/busybox /usr/local/bin/busybox

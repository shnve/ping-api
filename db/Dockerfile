# PISAC (spec-006 DA-8): misma imagen PostGIS (PG 13.5 + PostGIS 3.1) fijada por digest; sin cambio de motor
FROM postgis/postgis:13-3.1@sha256:ec995cadee05ab51dcee4771c7781336fa49456c24b742ab9eb811f9bab195d6

ENV POSTGRES_DB 'ping-api'
ENV POSTGRES_USER 'ping-api'
ENV POSTGRES_PASSWORD 'XXXXXX'

# Copiamos tu script original
ADD extension.sh /docker-entrypoint-initdb.d/11_init.sh

# CORRECCIÓN: Le damos permisos de ejecución (+x) en lugar de quitárselos (-x)
RUN chmod +x /docker-entrypoint-initdb.d/11_init.sh


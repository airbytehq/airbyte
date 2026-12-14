FROM python:3.13-slim
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
WORKDIR /build
COPY tools/decryption/pyproject.toml /build/codec/pyproject.toml
COPY tools/decryption/src /build/codec/src
COPY airbyte-integrations/connectors/source-attachment/pyproject.toml /build/source/pyproject.toml
COPY airbyte-integrations/connectors/source-attachment/source_attachment /build/source/source_attachment
RUN pip install --no-cache-dir /build/codec /build/source && rm -rf /build
RUN useradd --create-home --uid 1000 airbyte
USER airbyte
ENV AIRBYTE_ENTRYPOINT="source-attachment"
ENTRYPOINT ["source-attachment"]

"""
RabbitMQ Ingestion Worker

Consumes document ingestion messages from the `ingestion.documents` queue
published by the Spring Boot rebac-gateway. Processes documents through
the full ingestion pipeline with bounded retries (up to MAX_RETRIES) before
dead-lettering to `ingestion.documents.dlq` and reporting failure details.
"""

import asyncio
import json
import logging
import threading
import time
from typing import Optional

import pika

from src.api.config import get_settings
from src.ingestion.pipeline import ingest_document

logger = logging.getLogger(__name__)

INGESTION_EXCHANGE = "ingestion.exchange"
MAX_RETRIES = 3


class IngestionWorker:
    """
    RabbitMQ consumer that listens to the ingestion queue and processes
    document ingestion requests from the Spring Boot gateway.
    """

    def __init__(self, loop: Optional[asyncio.AbstractEventLoop] = None):
        self.settings = get_settings()
        self.loop = loop
        self.connection = None
        self.channel = None
        self._thread = None

    def start(self) -> None:
        """Start the worker in a background thread."""
        self._thread = threading.Thread(target=self._run, daemon=True, name="ingestion-worker")
        self._thread.start()
        logger.info("Ingestion worker started (background thread)")

    def _run(self) -> None:
        """Connect to RabbitMQ and start consuming."""
        try:
            params = pika.URLParameters(self.settings.rabbitmq_url)
            self.connection = pika.BlockingConnection(params)
            self.channel = self.connection.channel()

            dlq_name = f"{self.settings.ingestion_queue}.dlq"
            self.channel.queue_declare(queue=dlq_name, durable=True)
            self.channel.queue_declare(
                queue=self.settings.ingestion_queue,
                durable=True,
                arguments={
                    "x-dead-letter-exchange": "",
                    "x-dead-letter-routing-key": dlq_name,
                    "x-message-ttl": 86400000,
                },
            )

            self.channel.basic_qos(prefetch_count=1)
            self.channel.basic_consume(
                queue=self.settings.ingestion_queue,
                on_message_callback=self._on_message,
                auto_ack=False,
            )

            logger.info(f"Listening on queue: {self.settings.ingestion_queue}")
            self.channel.start_consuming()

        except Exception as e:
            logger.error(f"Ingestion worker error: {e}")

    @staticmethod
    def _get_retry_count(properties) -> int:
        headers = getattr(properties, "headers", None) or {}
        raw = headers.get("x-retry-count", 0)
        try:
            return max(0, int(raw))
        except (TypeError, ValueError):
            return 0

    def _on_message(self, channel, method, properties, body: bytes) -> None:
        """Process an ingestion message with bounded retries and DLQ routing."""
        retry_count = self._get_retry_count(properties)
        message = {}
        try:
            message = json.loads(body.decode("utf-8"))
            document_id = message.get("document_id", "unknown")
            title = message.get("title", "")

            logger.info(
                "Processing ingestion: document_id=%s, title=%s, attempt=%d",
                document_id,
                title,
                retry_count + 1,
            )

            coro = ingest_document(
                document_id=document_id,
                title=title,
                file_path=message.get("file_path", ""),
                mime_type=message.get("mime_type") or None,
                source_id=message.get("source_id", ""),
                content=message.get("content") or None,
                content_base64=message.get("content_base64") or None,
                minio_bucket=message.get("minio_bucket") or None,
                minio_object_key=message.get("minio_object_key") or None,
            )
            if self.loop and self.loop.is_running():
                chunk_count = asyncio.run_coroutine_threadsafe(coro, self.loop).result(timeout=300)
            else:
                chunk_count = asyncio.run(coro)

            self._update_status(document_id, "INDEXED", chunk_count, retry_count=retry_count)
            channel.basic_ack(delivery_tag=method.delivery_tag)
            logger.info(f"Ingestion completed: document_id={document_id}, chunks={chunk_count}")

        except json.JSONDecodeError as e:
            logger.error(f"Invalid JSON in ingestion message (routing to DLQ): {e}")
            channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)

        except (FileNotFoundError, ValueError) as e:
            doc_id = message.get("document_id", "unknown")
            err_msg = f"{type(e).__name__}: {e}"
            logger.error("Permanent ingestion failure for document_id=%s: %s", doc_id, err_msg)
            self._update_status(doc_id, "ERROR", 0, error_message=err_msg, retry_count=retry_count)
            channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)

        except Exception as e:
            doc_id = message.get("document_id", "unknown")
            err_msg = f"{type(e).__name__}: {e}"
            if retry_count < MAX_RETRIES:
                next_retry = retry_count + 1
                backoff = min(2 ** retry_count, 4)
                logger.warning(
                    "Transient ingestion error for document_id=%s (retry %d/%d in %ds): %s",
                    doc_id,
                    next_retry,
                    MAX_RETRIES,
                    backoff,
                    err_msg,
                )
                time.sleep(backoff)
                headers = dict(getattr(properties, "headers", None) or {})
                headers["x-retry-count"] = next_retry
                channel.basic_publish(
                    exchange=INGESTION_EXCHANGE,
                    routing_key=self.settings.ingestion_queue,
                    body=body,
                    properties=pika.BasicProperties(
                        delivery_mode=2,
                        content_type="application/json",
                        headers=headers,
                    ),
                )
                channel.basic_ack(delivery_tag=method.delivery_tag)
            else:
                final_err = f"Exhausted {MAX_RETRIES} retries: {err_msg}"
                logger.error("Dead-lettering document_id=%s: %s", doc_id, final_err)
                self._update_status(doc_id, "ERROR", 0, error_message=final_err, retry_count=retry_count)
                channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)

    def _update_status(
        self,
        document_id: str,
        status: str,
        chunk_count: int = 0,
        error_message: Optional[str] = None,
        retry_count: Optional[int] = None,
    ) -> None:
        """Callback to Spring Boot gateway to update document ingestion status and errors."""
        try:
            import httpx

            payload: dict[str, object] = {"status": status, "chunkCount": chunk_count}
            if error_message is not None:
                payload["errorMessage"] = error_message[:1000]
            if retry_count is not None:
                payload["retryCount"] = retry_count

            url = f"{self.settings.gateway_base_url}/internal/documents/{document_id}/status"
            httpx.put(url, json=payload, timeout=10)
            logger.debug(f"Updated status for {document_id}: {status} (chunks={chunk_count})")
        except Exception as e:
            logger.warning(f"Failed to update status for {document_id}: {e}")

    def stop(self) -> None:
        """Stop the worker."""
        if self.channel:
            self.channel.stop_consuming()
        if self.connection:
            self.connection.close()
        logger.info("Ingestion worker stopped")

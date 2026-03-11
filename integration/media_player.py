from __future__ import annotations

import logging
from datetime import timedelta
from typing import Any

from homeassistant.components import media_source
from homeassistant.components.media_player import (
    MediaPlayerEntity,
    MediaPlayerEntityFeature,
    MediaPlayerState,
)
from homeassistant.components.media_player.browse_media import async_process_play_media_url
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from .const import (
    CONF_DEVICE_ID,
    CONF_HOST,
    CONF_NAME,
    CONF_POLL_INTERVAL,
    CONF_PORT,
    DEFAULT_POLL_INTERVAL,
    DOMAIN,
)

_LOGGER = logging.getLogger(__name__)

STANDBY_MANUFACTURERS = {"sdmc", "haier"}


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    async_add_entities([FireLocalPlayerEntity(hass, entry)], True)


class FireLocalPlayerEntity(MediaPlayerEntity):
    _attr_supported_features = (
        MediaPlayerEntityFeature.PLAY_MEDIA
        | MediaPlayerEntityFeature.STOP
        | MediaPlayerEntityFeature.VOLUME_SET
        | MediaPlayerEntityFeature.VOLUME_MUTE
        | MediaPlayerEntityFeature.TURN_ON
    )
    _attr_media_content_type = "music"
    _attr_icon = "mdi:speaker-wireless"
    _attr_should_poll = True

    def __init__(self, hass: HomeAssistant, entry: ConfigEntry) -> None:
        self.hass = hass
        self.entry = entry

        self.host = entry.data[CONF_HOST]
        self.port = entry.data[CONF_PORT]
        self.device_id = entry.data[CONF_DEVICE_ID]

        self._attr_unique_id = f"fire_local_player_media_{self.device_id}"

        self._attr_state = MediaPlayerState.IDLE
        self._attr_available = True
        self._attr_volume_level = 0.0
        self._attr_is_volume_muted = False
        self._status_data: dict[str, Any] = {}

    @property
    def name(self) -> str:
        return self.entry.options.get(
            CONF_NAME, self.entry.data.get(CONF_NAME, "Fire Local Player")
        )

    @property
    def scan_interval(self) -> timedelta:
        seconds = int(self.entry.options.get(CONF_POLL_INTERVAL, DEFAULT_POLL_INTERVAL))
        return timedelta(seconds=seconds)

    @property
    def available(self) -> bool:
        return self._attr_available

    def _is_streamer_standby(self, data: dict[str, Any]) -> bool:
        manufacturer = str(data.get("manufacturer", "")).strip().lower()
        state = str(data.get("state", "")).strip().lower()
        muted = bool(data.get("muted", False))

        try:
            volume = float(data.get("volume", 0.0))
        except (TypeError, ValueError):
            volume = 0.0

        return (
            manufacturer in STANDBY_MANUFACTURERS
            and state == "idle"
            and muted is True
            and volume <= 0.001
        )

    @property
    def device_info(self) -> DeviceInfo:
        manufacturer = self._status_data.get("manufacturer", "Amazon")
        model = self._status_data.get("model", "Fire Device")
        sw_version = self._status_data.get("app_version", "unknown")

        return DeviceInfo(
            identifiers={(DOMAIN, self.device_id)},
            name=self.name,
            manufacturer=manufacturer,
            model=model,
            sw_version=sw_version,
            configuration_url=f"http://{self.host}:{self.port}/status",
        )

    async def async_update(self) -> None:
        session = async_get_clientsession(self.hass)
        url = f"http://{self.host}:{self.port}/status"

        try:
            async with session.get(url, timeout=5) as resp:
                if resp.status != 200:
                    self._attr_available = False
                    self._attr_state = MediaPlayerState.OFF
                    return

                data = await resp.json()
                self._status_data = data

                self._attr_available = (
                    data.get("status") == "ok"
                    and bool(data.get("service_running", False))
                )

                self._attr_volume_level = float(data.get("volume", 0.0))
                self._attr_is_volume_muted = bool(data.get("muted", False))

                if self._is_streamer_standby(data):
                    self._attr_state = MediaPlayerState.OFF
                    return

                state = str(data.get("state", "idle")).strip().lower()
                if state == "playing":
                    self._attr_state = MediaPlayerState.PLAYING
                elif state == "buffering":
                    self._attr_state = MediaPlayerState.BUFFERING
                elif state == "idle":
                    self._attr_state = MediaPlayerState.IDLE
                else:
                    self._attr_state = MediaPlayerState.IDLE

        except Exception:
            _LOGGER.exception(
                "Failed updating Fire Local Player %s at %s:%s",
                self.name,
                self.host,
                self.port,
            )
            self._attr_available = False
            self._attr_state = MediaPlayerState.OFF

    async def async_play_media(
        self,
        media_type: str,
        media_id: str,
        **kwargs: Any,
    ) -> None:
        if self._is_streamer_standby(self._status_data):
            return


        if media_source.is_media_source_id(media_id):
            play_item = await media_source.async_resolve_media(
                self.hass, media_id, self.entity_id
            )
            media_id = async_process_play_media_url(self.hass, play_item.url)

        payload = {"url": media_id}

        if "volume" in kwargs and kwargs["volume"] is not None:
            payload["volume"] = float(kwargs["volume"])

        session = async_get_clientsession(self.hass)
        url = f"http://{self.host}:{self.port}/play"

        async with session.post(url, json=payload, timeout=10) as resp:
            resp.raise_for_status()

        await self.async_update()
        self.async_write_ha_state()

    async def async_media_stop(self) -> None:
        session = async_get_clientsession(self.hass)
        url = f"http://{self.host}:{self.port}/stop"

        async with session.post(url, json={}, timeout=5) as resp:
            resp.raise_for_status()

        await self.async_update()
        self.async_write_ha_state()

    async def async_turn_on(self) -> None:
        """No-op for standby/off devices.

        We intentionally do not try to wake Android TV streamers from this
        integration. Wake-up should be handled by the Android TV integration.
        """
        await self.async_update()
        self.async_write_ha_state()
    
    async def async_set_volume_level(self, volume: float) -> None:
        session = async_get_clientsession(self.hass)
        url = f"http://{self.host}:{self.port}/volume"

        async with session.post(url, json={"level": float(volume)}, timeout=5) as resp:
            resp.raise_for_status()

        await self.async_update()
        self.async_write_ha_state()

    async def async_mute_volume(self, mute: bool) -> None:
        session = async_get_clientsession(self.hass)
        url = f"http://{self.host}:{self.port}/mute"

        async with session.post(url, json={"muted": bool(mute)}, timeout=5) as resp:
            resp.raise_for_status()

        await self.async_update()
        self.async_write_ha_state()

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        return {
            "device_id": self._status_data.get("device_id"),
            "device_name": self._status_data.get("device_name"),
            "service_running": self._status_data.get("service_running"),
            "server_running": self._status_data.get("server_running"),
            "player_state_raw": self._status_data.get("state"),
            "current_url": self._status_data.get("url"),
            "uptime_ms": self._status_data.get("uptime_ms"),
            "last_request_ms": self._status_data.get("last_request_ms"),
            "last_play_started_ms": self._status_data.get("last_play_started_ms"),
            "ip": self._status_data.get("ip"),
            "app_version": self._status_data.get("app_version"),
            "standby_inferred": self._is_streamer_standby(self._status_data),
        }
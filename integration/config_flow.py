from __future__ import annotations

import voluptuous as vol
from homeassistant import config_entries
from homeassistant.core import callback
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.selector import (
    NumberSelector,
    NumberSelectorConfig,
    NumberSelectorMode,
    TextSelector,
    TextSelectorConfig,
)

from .const import (
    CONF_DEVICE_ID,
    CONF_HOST,
    CONF_NAME,
    CONF_POLL_INTERVAL,
    CONF_PORT,
    DEFAULT_NAME,
    DEFAULT_POLL_INTERVAL,
    DEFAULT_PORT,
    DOMAIN,
)


class FireLocalPlayerConfigFlow(config_entries.ConfigFlow, domain=DOMAIN):
    VERSION = 1

    async def async_step_user(self, user_input=None):
        errors = {}

        if user_input is not None:
            host = user_input[CONF_HOST]
            port = int(user_input[CONF_PORT])
            name = user_input[CONF_NAME]

            url = f"http://{host}:{port}/status"
            session = async_get_clientsession(self.hass)

            try:
                async with session.get(url, timeout=5) as resp:
                    if resp.status != 200:
                        errors["base"] = "cannot_connect"
                    else:
                        data = await resp.json()
                        if data.get("status") != "ok":
                            errors["base"] = "cannot_connect"
                        else:
                            device_id = data.get("device_id") or f"{host}:{port}"
            except Exception:
                errors["base"] = "cannot_connect"
            else:
                if not errors:
                    await self.async_set_unique_id(device_id)
                    self._abort_if_unique_id_configured()

                    return self.async_create_entry(
                        title=name,
                        data={
                            CONF_HOST: host,
                            CONF_PORT: port,
                            CONF_NAME: name,
                            CONF_DEVICE_ID: device_id,
                        },
                        options={
                            CONF_POLL_INTERVAL: DEFAULT_POLL_INTERVAL,
                            CONF_NAME: name,
                        },
                    )

        schema = vol.Schema(
            {
                vol.Required(CONF_NAME, default=DEFAULT_NAME): TextSelector(
                    TextSelectorConfig()
                ),
                vol.Required(CONF_HOST): TextSelector(TextSelectorConfig()),
                vol.Required(CONF_PORT, default=DEFAULT_PORT): NumberSelector(
                    NumberSelectorConfig(
                        min=1,
                        max=65535,
                        mode=NumberSelectorMode.BOX,
                        step=1,
                    )
                ),
            }
        )

        return self.async_show_form(
            step_id="user",
            data_schema=schema,
            errors=errors,
        )

    @staticmethod
    @callback
    def async_get_options_flow(config_entry):
        return FireLocalPlayerOptionsFlow(config_entry)


class FireLocalPlayerOptionsFlow(config_entries.OptionsFlow):
    def __init__(self, config_entry):
        self._config_entry = config_entry

    async def async_step_init(self, user_input=None):
        if user_input is not None:
            return self.async_create_entry(title="", data=user_input)

        current_name = self._config_entry.options.get(
            CONF_NAME, self._config_entry.data.get(CONF_NAME, DEFAULT_NAME)
        )
        current_poll = int(
            self._config_entry.options.get(CONF_POLL_INTERVAL, DEFAULT_POLL_INTERVAL)
        )

        schema = vol.Schema(
            {
                vol.Required(CONF_NAME, default=current_name): TextSelector(
                    TextSelectorConfig()
                ),
                vol.Required(CONF_POLL_INTERVAL, default=current_poll): NumberSelector(
                    NumberSelectorConfig(
                        min=1,
                        max=60,
                        mode=NumberSelectorMode.BOX,
                        step=1,
                        unit_of_measurement="s",
                    )
                ),
            }
        )

        return self.async_show_form(step_id="init", data_schema=schema)
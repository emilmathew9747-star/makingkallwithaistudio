import json
import os
import unittest
from unittest.mock import patch

import jwt
from aiohttp.test_utils import AioHTTPTestCase

from token_server import build_app, create_livekit_token


class TestTokenServer(AioHTTPTestCase):
    async def get_application(self):
        return build_app()

    async def test_health_endpoint(self):
        resp = await self.client.request("GET", "/health")
        self.assertEqual(resp.status, 200)
        data = await resp.json()
        self.assertEqual(data["status"], "ok")
        self.assertEqual(data["service"], "kall-token-server")

    def test_create_livekit_token_valid_jwt(self):
        token = create_livekit_token(
            api_key="devkey",
            api_secret="secret_1234567890_secret_1234567890",
            room_name="kall-room-1",
            identity="android-user",
            metadata={"userName": "Boss"},
        )
        decoded = jwt.decode(token, "secret_1234567890_secret_1234567890", algorithms=["HS256"])
        self.assertEqual(decoded["iss"], "devkey")
        self.assertEqual(decoded["sub"], "android-user")
        self.assertEqual(decoded["video"]["room"], "kall-room-1")
        self.assertTrue(decoded["video"]["canPublish"])
        self.assertTrue(decoded["video"]["canPublishData"])

    def test_create_livekit_token_rejects_bad_room(self):
        with self.assertRaises(ValueError):
            create_livekit_token("k", "s", "bad room!", "user")

    async def test_token_endpoint_auth_and_generation(self):
        env = {
            "LIVEKIT_URL": "wss://example.livekit.cloud",
            "LIVEKIT_API_KEY": "devkey",
            "LIVEKIT_API_SECRET": "secret_1234567890_secret_1234567890",
            "KALL_SERVER_AUTH_TOKEN": "topsecret",
        }
        with patch.dict(os.environ, env, clear=False):
            unauth = await self.client.post("/token", json={"roomName": "kall-room-1"})
            self.assertEqual(unauth.status, 401)

            ok = await self.client.post(
                "/token",
                headers={"Authorization": "Bearer topsecret"},
                json={"roomName": "kall-room-1", "participantName": "phone1", "userName": "Boss"},
            )
            self.assertEqual(ok.status, 200)
            body = await ok.json()
            self.assertIn("token", body)
            self.assertEqual(body["livekitUrl"], "wss://example.livekit.cloud")
            self.assertEqual(body["roomName"], "kall-room-1")


if __name__ == "__main__":
    unittest.main()

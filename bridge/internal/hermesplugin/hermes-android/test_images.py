"""Tests for the image fetcher: what it refuses matters more than what it fetches."""
import os
import socket
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import images  # noqa: E402

PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32


def resolver(*addresses):
    return lambda host, port, type=None: [(socket.AF_INET, socket.SOCK_STREAM, 6, "", (a, port)) for a in addresses]


class FakeResponse:
    def __init__(self, status, body=b"", location=None):
        self.status, self.body, self.location = status, body, location

    def getheader(self, name):
        return self.location if name == "Location" else None

    def read(self, n):
        return self.body[:n]


class FakeConnection:
    """Answers by host; records which address each request went to."""

    responses = {}
    opened = []

    def __init__(self, host, address):
        self.host, self.address = host, address
        FakeConnection.opened.append((host, address))

    def request(self, method, path, headers=None):
        self.path = path

    def getresponse(self):
        return FakeConnection.responses[self.host]

    def close(self):
        pass


class ImagesTest(unittest.TestCase):
    def setUp(self):
        FakeConnection.responses, FakeConnection.opened = {}, []

    def test_only_plain_https_urls(self):
        for url in ["http://example.com/a.png", "https://user:pw@example.com/a.png", "https://example.com:8443/a.png",
                    "file:///etc/passwd", "https:///nohost", None, "https://example.com/" + "a" * 3000]:
            with self.assertRaises(ValueError, msg=url):
                images.check_url(url)
        self.assertEqual(images.check_url("https://img.example.com/p/1.jpg?w=300"), ("img.example.com", "/p/1.jpg?w=300"))

    def test_only_public_addresses(self):
        for private in ["127.0.0.1", "10.0.0.5", "192.168.1.2", "169.254.169.254", "100.64.0.1", "::1", "fd00::1"]:
            with self.assertRaises(ValueError, msg=private):
                images.public_address("cdn.example.com", resolver("93.184.216.34", private))
        with self.assertRaises(ValueError):
            images.public_address("127.0.0.1", resolver("127.0.0.1"))
        self.assertEqual(images.public_address("cdn.example.com", resolver("93.184.216.34")), "93.184.216.34")

    def test_connects_to_the_checked_address_and_rechecks_redirects(self):
        FakeConnection.responses = {
            "cdn.example.com": FakeResponse(302, location="https://inside.example.com/secret"),
            "inside.example.com": FakeResponse(200, PNG),
        }
        addresses = {"cdn.example.com": "93.184.216.34", "inside.example.com": "10.0.0.9"}
        resolve = lambda host, port, type=None: resolver(addresses[host])(host, port)
        with self.assertRaises(ValueError):
            images.fetch("https://cdn.example.com/a.png", resolve, FakeConnection)
        self.assertEqual(FakeConnection.opened, [("cdn.example.com", "93.184.216.34")])

    def test_only_images_and_not_too_big(self):
        resolve = resolver("93.184.216.34")
        FakeConnection.responses = {"cdn.example.com": FakeResponse(200, b"<html>hi</html>")}
        with self.assertRaises(ValueError):
            images.fetch("https://cdn.example.com/a.png", resolve, FakeConnection)
        FakeConnection.responses = {"cdn.example.com": FakeResponse(200, PNG + b"\x00" * images.MAX_BYTES)}
        with self.assertRaises(ValueError):
            images.fetch("https://cdn.example.com/a.png", resolve, FakeConnection)
        FakeConnection.responses = {"cdn.example.com": FakeResponse(200, PNG)}
        self.assertEqual(images.fetch("https://cdn.example.com/a.png", resolve, FakeConnection), ("image/png", PNG))
        self.assertEqual(images.sniff(b"RIFF\x00\x00\x00\x00WEBPVP8 "), "image/webp")

    def test_keeps_what_it_fetched(self):
        calls = []

        def fetcher(url):
            calls.append(url)
            return "image/png", PNG

        with tempfile.TemporaryDirectory() as folder:
            first = images.get_image({"url": "https://cdn.example.com/a.png"}, folder, fetcher)
            again = images.get_image({"url": "https://cdn.example.com/a.png"}, folder, fetcher)
        self.assertEqual(first["mime"], "image/png")
        self.assertEqual(first["data_base64"], again["data_base64"])
        self.assertEqual(len(calls), 1)
        self.assertIn("error", images.get_image({"url": "http://cdn.example.com/a.png"}, "/nonexistent", fetcher))


if __name__ == "__main__":
    unittest.main()

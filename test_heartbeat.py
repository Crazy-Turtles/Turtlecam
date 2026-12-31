import time
import unittest
from remote_capture import Heartbeat


class WatchTests(unittest.TestCase):
    def setUp(self):
        self.h = Heartbeat()
        self.t = time.monotonic()

    def feed(self, seconds, message):
        self.h.update(message, self.t+seconds)
        return self.h.status()

    def test_oversized_deadline_does_not_kill_or_refresh_watchdog(self):
        self.feed(0,"4 active 1 6000")
        self.assertTrue(self.feed(5,"4 active 2 "+"9"*5000)["alert"])
        self.assertFalse(self.feed(6,"4 active 3 6000")["alert"])

    def test_disconnect_needs_observed_take(self):
        self.assertFalse(self.feed(0, "")["alert"])
        self.feed(1, "22 active 23 6000")
        self.assertFalse(self.feed(4, "")["alert"])
        self.assertTrue(self.feed(5, "")["ringing"])
        self.h.silence()
        self.assertFalse(self.feed(8, "")["ringing"])
        self.assertFalse(self.feed(9, "22 active 47 6000")["alert"])

    def test_stalled_frame_with_healthy_link(self):
        self.feed(0,"1 active 1 6000")
        self.assertTrue(self.feed(6,"1 active 1 6000")["alert"])
        self.assertFalse(self.feed(7,"1 saving 1 12000")["alert"])
        self.assertFalse(self.feed(17,"1 saving 1 12000")["alert"])
        self.assertFalse(self.feed(18,"1 end 0 0")["alert"])
        self.assertFalse(self.feed(99,"")["alert"])

    def test_restart_and_fault(self):
        self.feed(0,"1 active 0 6000")
        self.assertTrue(self.feed(2,"0 idle 0 0")["alert"])
        for i in [1,2,3]:
            self.feed(3*i, f"{i+1} active 1 6000")
            self.assertTrue(self.feed(3*i+1,f"{i+1} end {i} 0")["alert"])

    def test_time_lapse(self):
        self.feed(0,"9 active 0 33000")
        self.assertFalse(self.feed(20,"9 active 0 33000")["alert"])
        self.assertFalse(self.feed(29,"9 active 1 33000")["alert"])

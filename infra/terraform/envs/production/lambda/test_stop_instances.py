import os
import unittest

import stop_instances


class FakeEc2:
    def __init__(self, pages):
        self.pages, self.filters, self.stopped = pages, None, None

    def get_paginator(self, name):
        assert name == "describe_instances"
        return self

    def paginate(self, Filters):
        self.filters = {f["Name"]: f["Values"] for f in Filters}
        return self.pages

    def stop_instances(self, InstanceIds):
        self.stopped = InstanceIds


def page(*ids):
    return {"Reservations": [{"Instances": [{"InstanceId": i} for i in ids]}]}


class StopInstancesTest(unittest.TestCase):
    def setUp(self):
        os.environ.update(PROJECT="yawar", ENVIRONMENT="production")

    def test_stops_every_running_instance_of_the_environment(self):
        ec2 = FakeEc2([page("i-1", "i-2"), page("i-3")])

        result = stop_instances.handler({}, None, ec2=ec2)

        self.assertEqual(ec2.stopped, ["i-1", "i-2", "i-3"])
        self.assertEqual(result, {"stopped": ["i-1", "i-2", "i-3"]})
        self.assertEqual(ec2.filters, {"tag:Project": ["yawar"], "tag:Environment": ["production"],
                                       "instance-state-name": ["running"]})

    def test_does_nothing_when_nothing_runs(self):
        ec2 = FakeEc2([{"Reservations": []}])

        self.assertEqual(stop_instances.handler({}, None, ec2=ec2), {"stopped": []})
        self.assertIsNone(ec2.stopped)


if __name__ == "__main__":
    unittest.main()

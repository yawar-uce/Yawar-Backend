"""Stops the running instances of one Yawar environment (tags Project and Environment)."""
import os


def handler(event, context, ec2=None):
    if ec2 is None:
        import boto3  # provided by the Lambda runtime

        ec2 = boto3.client("ec2")
    filters = [
        {"Name": "tag:Project", "Values": [os.environ["PROJECT"]]},
        {"Name": "tag:Environment", "Values": [os.environ["ENVIRONMENT"]]},
        {"Name": "instance-state-name", "Values": ["running"]},
    ]
    ids = [
        instance["InstanceId"]
        for page in ec2.get_paginator("describe_instances").paginate(Filters=filters)
        for reservation in page["Reservations"]
        for instance in reservation["Instances"]
    ]
    if ids:
        ec2.stop_instances(InstanceIds=ids)
    print(f"stopped: {ids}")
    return {"stopped": ids}

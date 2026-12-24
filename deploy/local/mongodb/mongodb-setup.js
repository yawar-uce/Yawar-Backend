// Initiates the replica set rs0 and creates the account of ms-campaigns (YAW-406). Run by mongodb-setup.sh with
// `mongosh --nodb`. Idempotent: it initiates only a server that was never initiated, and an account that exists only
// gets its password and roles set again, so a volume created before a password change keeps working.
// The passwords come from the environment and are never printed.
const env = process.env;
const adminUser = env.MONGO_INITDB_ROOT_USERNAME || "admin";
const database = env.CAMPAIGNS_DB_NAME || "campaigns_db";
const appUser = env.CAMPAIGNS_DB_USER || "campaigns_app";

const admin = new Mongo(
    "mongodb://" + encodeURIComponent(adminUser) + ":" + encodeURIComponent(env.MONGO_INITDB_ROOT_PASSWORD)
    + "@127.0.0.1:27017/admin?directConnection=true&serverSelectionTimeoutMS=2000").getDB("admin");

function initiated() {
    try {
        return admin.runCommand({replSetGetStatus: 1}).ok === 1;
    } catch (error) {
        if (error.codeName === "NotYetInitialized") {
            return false;
        }
        throw error;   // the temporary server of the first start has no replication: try again later
    }
}

if (!initiated()) {
    // The name the other containers use. ms-campaigns connects directly and never asks for the member list.
    admin.runCommand({replSetInitiate: {_id: "rs0", members: [{_id: 0, host: env.MONGODB_MEMBER_HOST || "mongodb:27017"}]}});
}

let primary = false;
for (let i = 0; i < 60 && !primary; i++) {
    primary = admin.runCommand({hello: 1}).isWritablePrimary === true;
    if (!primary) {
        sleep(500);
    }
}
if (!primary) {
    throw new Error("the node did not become primary");
}

// Its own database only: it can read and write its collections and create their indexes, nothing else.
const app = admin.getSiblingDB(database);
const roles = [{role: "readWrite", db: database}];
if (app.getUser(appUser) === null) {
    app.createUser({user: appUser, pwd: env.CAMPAIGNS_DB_PASSWORD, roles: roles});
} else {
    app.updateUser(appUser, {pwd: env.CAMPAIGNS_DB_PASSWORD, roles: roles});
}

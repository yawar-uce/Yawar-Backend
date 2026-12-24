// Health check of the mongodb service (YAW-406), run with `mongosh --nodb`: healthy only when ms-campaigns could work,
// that is, its account signs in to its database and the node is the primary of the replica set.
const env = process.env;
const database = env.CAMPAIGNS_DB_NAME || "campaigns_db";
const db = new Mongo(
    "mongodb://" + encodeURIComponent(env.CAMPAIGNS_DB_USER || "campaigns_app") + ":"
    + encodeURIComponent(env.CAMPAIGNS_DB_PASSWORD) + "@127.0.0.1:27017/" + database
    + "?directConnection=true&serverSelectionTimeoutMS=2000").getDB(database);
if (db.runCommand({hello: 1}).isWritablePrimary !== true) {
    throw new Error("not the primary yet");
}

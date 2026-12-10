const appDbName = process.env.MONGO_INITDB_DATABASE || "promanage";
const appUser = process.env.MONGO_APP_USER || "promanage_app";
const appPassword = process.env.MONGO_APP_PASSWORD || "promanage_app_dev_pw";

const targetDb = db.getSiblingDB(appDbName);
if (!targetDb.getUser(appUser)) {
  targetDb.createUser({
    user: appUser,
    pwd: appPassword,
    roles: [{ role: "readWrite", db: appDbName }]
  });
}

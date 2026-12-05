import 'dotenv/config';
import { createMotionCamApp } from './server/src/app.ts';

const PORT = 3000;
const HOST = '0.0.0.0';

const { app, store, cleanup } = createMotionCamApp();

const server = app.listen(PORT, HOST, () => {
  console.log(`[MotionCam] Server listening on http://${HOST}:${PORT}`);
  if (store.needsAdminSetup()) {
    console.log(
      '[MotionCam] Initial setup pending: open the dashboard to create the Super Admin account, or set MOTIONCAM_ADMIN_PASSWORD in environment variables.',
    );
  }
});

function shutdown() {
  cleanup();
  server.close(() => process.exit(0));
}

process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

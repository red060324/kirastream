/// <reference types="vite/client" />
import type { KiraStreamBridge } from '@kirastream/shared-types';

declare global {
  interface Window {
    kirastream?: KiraStreamBridge;
  }
}

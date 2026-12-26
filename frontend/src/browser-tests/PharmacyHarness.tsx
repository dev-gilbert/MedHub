import {createElement} from 'react';
import {createRoot} from 'react-dom/client';
import PharmacyWorkspace from '../PharmacyWorkspace';

type RequestRecord={path:string;method:string;body:unknown};
declare global { interface Window { __pharmacyRequests:RequestRecord[] } }
type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
const facilityId='00000000-0000-0000-0000-000000000001';
const medication={id:'med-1',code:'SYN-001',name:'Synthetic medicine',strength:'10 mg',unit:'tablet',active:true};
const lot={id:'lot-1',medication_id:'med-1',name:'Synthetic medicine',lot_number:'LOT-1',expiry_date:'2099-12-31',balance:'10',expired:false};
let prescription={id:'rx-1',status:'PENDING',name:'Synthetic medicine',strength:'10 mg',patient_id:'synthetic-patient',quantity:'2',instructions:'Synthetic test dose'};
window.__pharmacyRequests=[];
const call:Call=async<T,>(path:string,init?:RequestInit):Promise<T>=>{
 const method=init?.method??'GET';
 const body=init?.body?JSON.parse(String(init.body)):null;
 window.__pharmacyRequests.push({path,method,body});
 if(path.endsWith('/catalog')&&method==='GET')return [medication] as T;
 if(path.endsWith('/catalog')&&method==='POST')return {id:'med-2'} as T;
 if(path.endsWith('/inventory'))return [lot] as T;
 if(path.endsWith('/ledger'))return [] as T;
 if(path.endsWith('/prescriptions')&&method==='GET')return [prescription] as T;
 if(path.endsWith('/review')){prescription={...prescription,status:body.approve?'APPROVED':'REJECTED'};return undefined as T;}
 if(path.endsWith('/dispense')){prescription={...prescription,status:'DISPENSED'};return {movementId:'movement-1'} as T;}
 return [] as T;
};
createRoot(document.getElementById('root')!).render(createElement(PharmacyWorkspace,{facilityId,call}));

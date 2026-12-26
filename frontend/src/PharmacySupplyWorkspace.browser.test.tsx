// @vitest-environment jsdom
import {act} from 'react';
import {createElement} from 'react';
import {createRoot} from 'react-dom/client';
import {afterEach,describe,expect,it} from 'vitest';
import PharmacySupplyWorkspace from './PharmacySupplyWorkspace';

type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
const facility='00000000-0000-0000-0000-000000000001';
const medication={id:'med-1',name:'Synthetic medicine',strength:'10 mg'};
const supplier={id:'supplier-1',name:'Synthetic supplier',supplier_code:'SUP-1'};

describe('PharmacySupplyWorkspace interactions',()=>{
 let root:ReturnType<typeof createRoot>,host:HTMLDivElement;
 afterEach(async()=>{if(root)await act(async()=>root.unmount());host?.remove();});

 it('creates a supplier and a draft purchase order through the workspace',async()=>{
  let suppliers:typeof supplier[]=[];
  let orders:Array<{id:string;order_number:string;status:string;supplier_name:string;ordered_units:number;received_units:number}>=[];
  const calls:Array<{path:string;init?:RequestInit}>=[];
  const call=(async <T,>(path:string,init?:RequestInit):Promise<T>=>{
   calls.push({path,init});
   if(path.endsWith('/suppliers')&&init?.method==='POST'){suppliers=[supplier];return {id:supplier.id} as T;}
   if(path.endsWith('/suppliers'))return suppliers as T;
   if(path.endsWith('/purchase-orders')&&init?.method==='POST'){
    orders=[{id:'po-1',order_number:'PO-SYN-1',status:'DRAFT',supplier_name:'Synthetic supplier',ordered_units:5,received_units:0}];
    return {id:'po-1'} as T;
   }
   if(path.endsWith('/purchase-orders'))return orders as T;
   if(path.endsWith('/catalog'))return [medication] as T;
   if(path.endsWith('/inventory'))return [] as T;
   if(path.endsWith('/alerts'))return [] as T;
   if(path.endsWith('/lines'))return [] as T;
   if(path.endsWith('/reconciliations'))return {id:'recon-1'} as T;
   return undefined as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacySupplyWorkspace,{facilityId:facility,call}));});
  const supplierForm=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="code"]'))!;
  (supplierForm.querySelector('[name="code"]') as HTMLInputElement).value='SUP-1';
  (supplierForm.querySelector('[name="name"]') as HTMLInputElement).value='Synthetic supplier';
  await act(async()=>supplierForm.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  expect(calls.some(c=>c.path.endsWith('/suppliers')&&c.init?.method==='POST')).toBe(true);

  const poForm=Array.from(host.querySelectorAll('form')).find(f=>f.querySelector('[name="orderNumber"]'))!;
  (poForm.querySelector('[name="supplierId"]') as HTMLSelectElement).value='supplier-1';
  (poForm.querySelector('[name="orderNumber"]') as HTMLInputElement).value='PO-SYN-1';
  (poForm.querySelector('[name="medicationId"]') as HTMLSelectElement).value='med-1';
  (poForm.querySelector('[name="quantity"]') as HTMLInputElement).value='5';
  (poForm.querySelector('[name="unitCost"]') as HTMLInputElement).value='2.50';
  await act(async()=>poForm.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true})));
  const poCall=calls.find(c=>c.path.endsWith('/purchase-orders')&&c.init?.method==='POST');
  expect(poCall).toBeTruthy();
  expect(JSON.parse(String(poCall!.init?.body))).toMatchObject({
   supplierId:'supplier-1',orderNumber:'PO-SYN-1',
   lines:[{medicationId:'med-1',quantity:'5',unitCost:'2.50'}]
  });
 });

 it('runs and reports an inventory reconciliation',async()=>{
  let calls=0;
  const call=(async <T,>(path:string):Promise<T>=>{
   if(path.endsWith('/suppliers'))return [] as T;
   if(path.endsWith('/purchase-orders'))return [] as T;
   if(path.endsWith('/catalog'))return [] as T;
   if(path.endsWith('/inventory'))return [] as T;
   if(path.endsWith('/reconciliations')){calls++;return {id:'recon-synthetic-1'} as T;}
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacySupplyWorkspace,{facilityId:facility,call}));});
  const button=Array.from(host.querySelectorAll('button')).find(b=>b.textContent==='Run reconciliation');
  expect(button).toBeTruthy();
  await act(async()=>button!.dispatchEvent(new MouseEvent('click',{bubbles:true})));
  expect(calls).toBe(1);
  expect(host.textContent).toContain('recon-synthetic-1');
 });

 it('shows valued inventory and explicitly identifies unvalued stock',async()=>{
  const call=(async <T,>(path:string):Promise<T>=>{
   if(path.endsWith('/suppliers'))return [] as T;
   if(path.endsWith('/purchase-orders'))return [] as T;
   if(path.endsWith('/catalog'))return [medication] as T;
   if(path.endsWith('/inventory'))return [] as T;
   if(path.endsWith('/alerts'))return [] as T;
   if(path.endsWith('/valuation'))return {currency:'RWF',summary:{
    total_units:'8.000',valued_units:'5.000',unvalued_units:'3.000',
    valued_inventory_value:'12.50',valued_lots:1,unvalued_lots:1
   },lots:[{id:'lot-valued',name:'Synthetic medicine',strength:'10 mg',lot_number:'LOT-V',
    on_hand_quantity:'5.000',unit_cost:'2.50',estimated_value:'12.50'},
    {id:'lot-unvalued',name:'Synthetic medicine',strength:'10 mg',lot_number:'LOT-U',
    on_hand_quantity:'3.000',unit_cost:null,estimated_value:null}]} as T;
   return [] as T;
  }) as Call;
  host=document.createElement('div');document.body.appendChild(host);root=createRoot(host);
  await act(async()=>{root.render(createElement(PharmacySupplyWorkspace,{facilityId:facility,call}));});
  expect(host.textContent).toContain('Inventory valuation');
  expect(host.textContent).toContain('12.50 RWF');
  expect(host.textContent).toContain('Unvalued');
 });

});

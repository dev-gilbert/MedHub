import {useCallback,useEffect,useState} from 'react';
import type {FormEvent} from 'react';

type Call=<T,>(path:string,init?:RequestInit)=>Promise<T>;
type Row={id:string;status?:string;[key:string]:unknown};

export default function PharmacySupplyWorkspace({facilityId,call}:{facilityId:string;call:Call}) {
 const base='/api/v1/facilities/'+facilityId+'/pharmacy';
 const supply=base+'/supply';
 const [suppliers,setSuppliers]=useState<Row[]>([]);
 const [orders,setOrders]=useState<Row[]>([]);
 const [catalog,setCatalog]=useState<Row[]>([]);
 const [lots,setLots]=useState<Row[]>([]);
 const [lines,setLines]=useState<Row[]>([]),[alerts,setAlerts]=useState<Row[]>([]),[valuation,setValuation]=useState<Record<string,unknown>|null>(null);
 const [selectedOrder,setSelectedOrder]=useState('');
 const [busy,setBusy]=useState(false),[error,setError]=useState(''),[notice,setNotice]=useState('');
 const load=useCallback(async()=>{
  try {
   const [s,o,c,l,a,v]=await Promise.all([
    call<Row[]>(supply+'/suppliers'),call<Row[]>(supply+'/purchase-orders'),
    call<Row[]>(base+'/catalog'),call<Row[]>(base+'/inventory'),call<Row[]>(supply+'/alerts'),call<Record<string,unknown>>(supply+'/valuation')
   ]);
   setSuppliers(s);setOrders(o);setCatalog(c);setLots(l);setAlerts(a);setValuation(v);
   setSelectedOrder(current=>current||o[0]?.id||'');
  } catch(e) {setError(String(e));}
 },[base,call,supply]);
 useEffect(()=>{void load();},[load]);
 const loadLines=useCallback(async()=>{
  if(!selectedOrder){setLines([]);return;}
  try{setLines(await call<Row[]>(supply+'/purchase-orders/'+selectedOrder+'/lines'));}
  catch(e){setError(String(e));}
 },[call,selectedOrder,supply]);
 useEffect(()=>{void loadLines();},[loadLines]);
 async function submit(e:FormEvent<HTMLFormElement>,path:string,build:(d:FormData)=>object) {
  e.preventDefault();const form=e.currentTarget;setBusy(true);setError('');setNotice('');
  try {
   await call(supply+path,{method:'POST',body:JSON.stringify(build(new FormData(form)))});
   form.reset();await load();await loadLines();setNotice('Saved successfully.');
  } catch(e) {setError(String(e));}
  finally {setBusy(false);}
 }
 const val=(d:FormData,k:string)=>String(d.get(k)??'');
 const availableLots=lots.filter(l=>!l.expired&&Number(l.balance)>0);
 return <section className="panel">
  <div className="split-heading"><h2>Pharmacy supply & stock control</h2><button className="quiet" onClick={()=>void load()}>Refresh</button></div>
  <p>Supplier receipts, inter-facility transfers, physical stocktakes and ledger reconciliation. All movements are traceable.</p>
  {error&&<p role="alert" className="error">{error}</p>}{notice&&<p role="status">{notice}</p>}
  {valuation&&<section className="list-row" aria-label="Inventory valuation">
   <h3>Inventory valuation · {String(valuation.currency??'RWF')}</h3>
   <small>Total units {String((valuation.summary as Record<string,unknown>)?.total_units??0)} · valued units {String((valuation.summary as Record<string,unknown>)?.valued_units??0)} · unvalued units {String((valuation.summary as Record<string,unknown>)?.unvalued_units??0)}</small>
   <strong>Valued inventory {String((valuation.summary as Record<string,unknown>)?.valued_inventory_value??0)} {String(valuation.currency??'RWF')}</strong>
   <small>Valued lots {String((valuation.summary as Record<string,unknown>)?.valued_lots??0)} · unvalued lots {String((valuation.summary as Record<string,unknown>)?.unvalued_lots??0)}</small>
   {((valuation.lots as Row[]|undefined)??[]).map(l=><small key={String(l.id)}>{String(l.name)} {String(l.strength)} · {String(l.lot_number)} · on hand {String(l.on_hand_quantity)} · {l.unit_cost===null?'Unvalued':String(l.unit_cost)+' / unit'} · value {String(l.estimated_value??'Not valued')}</small>)}
  </section>}
  <h3>Stock alerts</h3>
  {alerts.length===0?<p>No current low-stock or expiry alerts.</p>:<div className="list">{alerts.map(a=><p className="list-row" key={String(a.alert_type)+String(a.reference_id)}><strong>{String(a.alert_type).replaceAll("_"," ")}</strong><small>{String(a.name)} · {a.lot_number?String(a.lot_number):"Medication total"} · current {String(a.current_quantity)} · threshold {String(a.threshold_quantity)} {a.expiry_date?("· expires "+String(a.expiry_date)):""}</small></p>)}</div>}
  <form className="inline-form" onSubmit={e=>submit(e,"/reorder-levels",d=>({medicationId:val(d,"medicationId"),minimumOnHandQuantity:val(d,"minimum"),nearExpiryDays:val(d,"nearExpiryDays")}))}>
   <select name="medicationId" required defaultValue=""><option value="" disabled>Medication alert threshold</option>{catalog.map(m=><option key={m.id} value={m.id}>{String(m.name)} · {String(m.strength)}</option>)}</select>
   <input name="minimum" type="number" min="0" step="0.001" placeholder="Minimum on-hand quantity" required/>
   <input name="nearExpiryDays" type="number" min="0" max="365" step="1" defaultValue="30" required/>
   <button disabled={busy||!catalog.length}>Save alert thresholds</button>
  </form>
  <h3>Supplier register</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/suppliers',d=>({code:val(d,'code'),name:val(d,'name'),phone:val(d,'phone'),email:val(d,'email')}))}>
   <input name="code" placeholder="Supplier code" required/><input name="name" placeholder="Supplier name" required/>
   <input name="phone" placeholder="Phone"/><input name="email" type="email" placeholder="Email"/>
   <button disabled={busy}>Add supplier</button>
  </form>
  <div className="list">{suppliers.map(s=><p className="list-row" key={s.id}><strong>{String(s.name)}</strong><small>{String(s.supplier_code)} · {String(s.phone??'')} · {String(s.email??'')}</small></p>)}</div>
  <h3>Purchase order</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/purchase-orders',d=>({supplierId:val(d,'supplierId'),orderNumber:val(d,'orderNumber'),lines:[{medicationId:val(d,'medicationId'),quantity:val(d,'quantity'),unitCost:val(d,'unitCost')}]}))}>
   <select name="supplierId" required defaultValue=""><option value="" disabled>Select supplier</option>{suppliers.map(s=><option key={s.id} value={s.id}>{String(s.name)}</option>)}</select>
   <input name="orderNumber" placeholder="PO reference" required/>
   <select name="medicationId" required defaultValue=""><option value="" disabled>Select medication</option>{catalog.map(m=><option key={m.id} value={m.id}>{String(m.name)} · {String(m.strength)}</option>)}</select>
   <input name="quantity" type="number" min="0.001" step="0.001" placeholder="Ordered quantity" required/>
   <input name="unitCost" type="number" min="0" step="0.01" placeholder="Unit cost" required/>
   <button disabled={busy||!suppliers.length||!catalog.length}>Create draft PO</button>
  </form>
  <h3>Purchase order worklist</h3>
  <div className="list">{orders.map(o=><div className="list-row" key={o.id}>
   <button className="quiet" onClick={()=>setSelectedOrder(o.id)}><strong>{String(o.order_number)} · {String(o.supplier_name)}</strong><small>{String(o.status)} · {String(o.received_units)}/{String(o.ordered_units)} units received</small></button>
   {o.status==='DRAFT'&&<button className="quiet" disabled={busy} onClick={async()=>{setBusy(true);setError('');try{await call(supply+'/purchase-orders/'+o.id+'/approve',{method:'POST'});await load();setNotice('Purchase order approved.');}catch(e){setError(String(e));}finally{setBusy(false);}}}>Approve</button>}
  </div>)}</div>
  {selectedOrder&&<><h3>Receive supplier delivery</h3><p>Selected PO: {String(orders.find(o=>o.id===selectedOrder)?.order_number??selectedOrder)}</p>
   <div className="list">{lines.map(line=><p className="list-row" key={line.id}><strong>{String(line.name)} · {String(line.strength)}</strong><small>{String(line.received_quantity)} / {String(line.ordered_quantity)} received · {String(line.outstanding_quantity)} outstanding</small></p>)}</div>
   <form className="inline-form" onSubmit={e=>submit(e,'/purchase-orders/'+selectedOrder+'/receipts',d=>({receiptNumber:val(d,'receiptNumber'),idempotencyKey:val(d,'key'),lines:[{purchaseOrderLineId:val(d,'lineId'),lotNumber:val(d,'lotNumber'),expiryDate:val(d,'expiryDate'),quantity:val(d,'quantity')}]}))}>
    <input name="receiptNumber" placeholder="Goods received note" required/>
    <select name="lineId" required defaultValue=""><option value="" disabled>PO line</option>{lines.filter(l=>Number(l.outstanding_quantity)>0).map(l=><option key={l.id} value={l.id}>{String(l.name)} · outstanding {String(l.outstanding_quantity)}</option>)}</select>
    <input name="lotNumber" placeholder="Manufacturer lot number" required/>
    <input name="expiryDate" type="date" required/>
    <input name="quantity" type="number" min="0.001" step="0.001" placeholder="Received quantity" required/>
    <input name="key" placeholder="Unique receipt request key" required/>
    <button disabled={busy||!lines.some(l=>Number(l.outstanding_quantity)>0)}>Post receipt</button>
   </form>
  </>}
  <h3>Inter-facility stock transfer</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/transfers',d=>({destinationFacilityId:val(d,'destinationFacilityId'),sourceLotId:val(d,'lotId'),quantity:val(d,'quantity'),idempotencyKey:val(d,'key')}))}>
   <input name="destinationFacilityId" placeholder="Destination facility UUID" required/>
   <select name="lotId" required defaultValue=""><option value="" disabled>Available source lot</option>{availableLots.map(l=><option key={l.id} value={l.id}>{String(l.name)} · {String(l.lot_number)} · {String(l.balance)}</option>)}</select>
   <input name="quantity" type="number" min="0.001" step="0.001" placeholder="Transfer quantity" required/>
   <input name="key" placeholder="Unique transfer key" required/>
   <button disabled={busy||!availableLots.length}>Post transfer</button>
  </form>
  <h3>Physical stocktake</h3>
  <form className="inline-form" onSubmit={e=>submit(e,'/stocktakes',d=>({reference:val(d,'reference'),idempotencyKey:val(d,'key'),lines:[{lotId:val(d,'lotId'),countedQuantity:val(d,'countedQuantity')}]}))}>
   <input name="reference" placeholder="Stocktake reference" required/>
   <select name="lotId" required defaultValue=""><option value="" disabled>Lot to count</option>{lots.map(l=><option key={l.id} value={l.id}>{String(l.name)} · {String(l.lot_number)} · system {String(l.balance)}</option>)}</select>
   <input name="countedQuantity" type="number" min="0" step="0.001" placeholder="Physical count" required/>
   <input name="key" placeholder="Unique stocktake key" required/>
   <button disabled={busy||!lots.length}>Post stocktake</button>
  </form>
  <h3>Inventory reconciliation</h3>
  <p>Compares the protected lot balance against the append-only movement ledger and stores an immutable reconciliation run.</p>
  <button disabled={busy} onClick={async()=>{setBusy(true);setError('');setNotice('');try{const result=await call<{id:string}>(supply+'/reconciliations',{method:'POST'});setNotice('Reconciliation run recorded: '+result.id);await load();}catch(e){setError(String(e));}finally{setBusy(false);}}}>Run reconciliation</button>
 </section>;
}
